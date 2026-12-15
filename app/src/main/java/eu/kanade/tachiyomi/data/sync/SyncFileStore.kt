package eu.kanade.tachiyomi.data.sync

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Reads and writes the single sync file inside the user-picked folder.
 * Implementations must never throw: every failure is a [ReadResult] or a
 * `false` write, so a broken folder degrades sync to local-only.
 */
interface SyncFileStore {

    suspend fun read(): ReadResult

    /** Writes [text] as the new file contents, creating the file if needed. Returns success. */
    suspend fun write(text: String): Boolean

    /**
     * Writes [text] only if the file still reads as [expected] — the result
     * of the [read] this pass merged from — at the moment the write lands.
     * A file that changed under the pass ([WriteResult.Conflict]) is left
     * untouched, so a stale pass can never overwrite another device's
     * newer write with a merge of data that predates it.
     *
     * The write is addressed to the folder that [read] read from (H2):
     * a folder picked after the read does not redirect it, so a pass can
     * never land its merge in a folder it did not read.
     *
     * The default has no precondition and defers to [write]: stores that
     * can compare (see [SafSyncFileStore]) override it. A check followed by
     * a write is not atomic on a document provider, so this narrows the
     * window from a whole pass (a read, a merge and database work) to the
     * gap between two provider calls; it does not close it.
     */
    suspend fun writeIfUnchanged(text: String, expected: ReadResult): WriteResult =
        if (write(text)) WriteResult.Written else WriteResult.Failed

    /** Outcome of [writeIfUnchanged]. */
    enum class WriteResult {
        /** The write landed and, where the store verifies writes, was read back. */
        Written,

        /** The file no longer reads as the pass expected; nothing was written. */
        Conflict,

        /** The folder, the file or the write itself failed. Not a conflict: do not retry. */
        Failed,
    }

    sealed interface ReadResult {
        /** No folder has been picked yet — sync is simply not set up. */
        data object NoFolder : ReadResult

        /** Folder is reachable but holds no sync file yet (first sync). */
        data object NotFound : ReadResult

        /** The file's raw text. Parsing is the codec's job, not the store's. */
        data class Content(val text: String) : ReadResult

        /** A folder was picked but cannot be opened (permission lost, folder deleted, IO error). */
        data object Unavailable : ReadResult
    }

    companion object {
        const val FILE_NAME = "inkcurl-sync.json"
    }
}

/**
 * [SyncFileStore] backed by the Storage Access Framework.
 *
 * The store owns its provider calls through [SyncDocumentProvider] instead
 * of creating the file via UniFile: UniFile's `createFile` passes only the
 * base name ("inkcurl-sync") to the provider, and Google Drive's provider
 * answers that create with an empty folder of that name — so S1's writes
 * never landed and every attempt minted another folder. Here the file is
 * created with its full name, the created document is verified before use,
 * its URI is remembered in [SyncPreferences.syncFileUri], and every write
 * is read back before it counts as success.
 */
@Inject
class SafSyncFileStore(
    private val preferences: SyncPreferences,
    private val provider: SyncDocumentProvider,
) : SyncFileStore {

    /**
     * H2: the tree the most recent [read] addressed. A conditional write
     * belongs to the pass that produced its `expected` read, so both its
     * precondition re-read and the write itself are addressed to that
     * tree — a folder picked after the read cannot redirect them. A
     * later [read] re-binds it. A standalone [write] is its own
     * operation and uses the folder picked when it runs.
     */
    @Volatile
    private var lastReadTreeUri: String? = null

    override suspend fun read(): SyncFileStore.ReadResult {
        val treeUri = preferences.syncFolderUri.get()
        if (treeUri.isBlank()) return SyncFileStore.ReadResult.NoFolder
        lastReadTreeUri = treeUri
        return readFrom(treeUri)
    }

    override suspend fun write(text: String): Boolean {
        val treeUri = preferences.syncFolderUri.get()
        if (treeUri.isBlank()) return false
        return writeTo(treeUri, text)
    }

    override suspend fun writeIfUnchanged(
        text: String,
        expected: SyncFileStore.ReadResult,
    ): SyncFileStore.WriteResult {
        // Bound to the folder the expected read came from (see
        // [lastReadTreeUri]): the comparison re-reads through that same
        // folder, so it sees what the write would be replacing, and the
        // write lands there too — never in a folder picked mid-pass.
        val treeUri = lastReadTreeUri ?: preferences.syncFolderUri.get()
        if (treeUri.isBlank()) return SyncFileStore.WriteResult.Failed
        val current = readFrom(treeUri)
        if (current != expected) {
            return when (current) {
                is SyncFileStore.ReadResult.Content,
                SyncFileStore.ReadResult.NotFound,
                -> SyncFileStore.WriteResult.Conflict
                // The folder went away or cannot be read: that is a failure,
                // not a changed file, and retrying the merge cannot help.
                SyncFileStore.ReadResult.NoFolder,
                SyncFileStore.ReadResult.Unavailable,
                -> SyncFileStore.WriteResult.Failed
            }
        }
        return if (writeTo(treeUri, text)) {
            SyncFileStore.WriteResult.Written
        } else {
            SyncFileStore.WriteResult.Failed
        }
    }

    private suspend fun readFrom(treeUri: String): SyncFileStore.ReadResult = withContext(Dispatchers.IO) {
        try {
            if (provider.queryTreeRoot(treeUri) == null) {
                return@withContext SyncFileStore.ReadResult.Unavailable
            }
            val fileUri = resolveFileUri(treeUri, create = false)
                ?: return@withContext SyncFileStore.ReadResult.NotFound
            val text = provider.openInputStream(fileUri)?.use { it.readBytes().decodeToString() }
                ?: return@withContext SyncFileStore.ReadResult.Unavailable
            SyncFileStore.ReadResult.Content(text)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to read sync file" }
            SyncFileStore.ReadResult.Unavailable
        }
    }

    private suspend fun writeTo(treeUri: String, text: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (provider.queryTreeRoot(treeUri) == null) return@withContext false
            val fileUri = resolveFileUri(treeUri, create = true) ?: return@withContext false
            val bytes = text.encodeToByteArray()
            val stream = provider.openOutputStream(fileUri) ?: return@withContext false
            stream.use {
                it.write(bytes)
                it.flush()
            }
            // Verify the write actually landed: read the bytes back through
            // the same document. Only a matching read-back is a success —
            // a provider that minted the wrong item or dropped the write
            // must surface as a failure, not silence.
            val readBack = provider.openInputStream(fileUri)?.use { it.readBytes() }
                ?: return@withContext false
            readBack.contentEquals(bytes)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to write sync file" }
            false
        }
    }

    /**
     * Finds the sync file inside the picked folder, creating it when
     * [create] is set. Returns the file's document URI, or null.
     *
     * Resolution order: a listing of the folder's children matched by
     * exact name, files only — the listing is authoritative. When matches
     * exist, the most recently modified wins and its URI replaces the
     * remembered one in [SyncPreferences]. Only when the listing is empty
     * does the remembered URI get a say: child listings can lag behind a
     * create, so a just-created file may be invisible to the listing while
     * still being perfectly usable. With [create], a missing file is
     * created with its full display name and verified; if the provider
     * minted the wrong thing (a directory, a different name), that one
     * item is deleted again and resolution fails rather than writing into
     * it or minting a second one.
     *
     * Why the listing beats the remembered URI: convergence. When two
     * devices each created a file before either had seen the other's
     * (Drive happily holds duplicate display names), a remembered-first
     * check locks each device onto its own file forever and the two
     * libraries never meet — this exact split-brain happened live. With
     * the listing first, every device adopts the current winner; a device
     * whose file loses the race re-publishes its local state into the
     * winner on its next merge (merges are union, newer-readAt-wins), so
     * no data is lost by switching. The stale duplicate is left untouched
     * — deleting the user's files is not this fix's business.
     */
    private fun resolveFileUri(treeUri: String, create: Boolean): String? {
        val matches = provider.listChildren(treeUri)
            .filter { it.displayName == SyncFileStore.FILE_NAME && !it.isDirectory }
        // Duplicates can exist (other tools, older bugs, two devices that
        // each created the file before seeing the other's): the most
        // recently modified wins, deterministically.
        val chosen = matches.maxWithOrNull(compareBy({ it.lastModified }, { it.uri }))
        if (chosen != null) {
            rememberFileUri(treeUri, chosen.uri)
            return chosen.uri
        }

        // The listing holds no sync file — either there genuinely is none
        // yet, or the provider's listing lags behind a recent create. A
        // remembered URI that still validates AND belongs to this tree
        // covers the lag case without ever adopting another folder's file (H2/T3).
        val remembered = preferences.syncFileUri.get()
        if (remembered.isNotBlank()) {
            if (provider.isDocumentInTree(treeUri, remembered)) {
                val doc = provider.queryDocument(remembered)
                if (doc != null && doc.displayName == SyncFileStore.FILE_NAME && !doc.isDirectory) {
                    return remembered
                }
            } else if (preferences.syncFolderUri.get() == treeUri) {
                preferences.syncFileUri.set("")
            }
        }

        if (!create) return null

        val createdUri = provider.createDocument(treeUri, MIME_TYPE_JSON, SyncFileStore.FILE_NAME)
            ?: return null
        val created = provider.queryDocument(createdUri)
        if (created == null || created.displayName != SyncFileStore.FILE_NAME || created.isDirectory) {
            try {
                provider.deleteDocument(createdUri)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Failed to clean up mis-created sync document" }
            }
            return null
        }
        rememberFileUri(treeUri, createdUri)
        return createdUri
    }

    /**
     * Remembers [fileUri] only while [treeUri] is still the picked folder, so a
     * late in-flight resolve on an old folder cannot repopulate [SyncPreferences.syncFileUri]
     * after the picker switched folders and cleared it.
     */
    private fun rememberFileUri(treeUri: String, fileUri: String) {
        if (preferences.syncFolderUri.get() == treeUri) {
            preferences.syncFileUri.set(fileUri)
        }
    }

    private companion object {
        const val MIME_TYPE_JSON = "application/json"
    }
}
