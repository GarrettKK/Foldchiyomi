package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.database.Cursor
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import java.io.InputStream
import java.io.OutputStream

/**
 * The raw document-provider operations the sync file store needs, isolated
 * behind a seam so the store can be tested against a fake provider.
 *
 * This seam exists because the layer it wraps is where S1 broke: the store
 * created its file through UniFile, whose `createFile` splits the display
 * name at the extension and calls the provider with the base name only —
 * and Google Drive's provider turns that create into an empty FOLDER named
 * "inkcurl-sync" instead of the file "inkcurl-sync.json", on every attempt.
 * The store now owns its [DocumentsContract] calls through this interface,
 * and the tests drive it with a fake that reproduces Drive's behaviour
 * (see `SafSyncFileStoreTest`).
 *
 * Implementations may throw on provider errors; the store handles every
 * failure. URIs are passed as strings so the seam stays free of Android
 * types in tests.
 */
interface SyncDocumentProvider {

    data class Document(
        /** Full document URI (tree-scoped), usable with the other operations. */
        val uri: String,
        val displayName: String,
        val mimeType: String,
        val lastModified: Long,
    ) {
        val isDirectory: Boolean get() = mimeType == MIME_TYPE_DIR
    }

    /** The picked folder itself, or null when it can't be reached (permission lost, deleted). */
    fun queryTreeRoot(treeUri: String): Document?

    /**
     * Direct children of the picked folder. Listings may lag behind a
     * just-finished create — a new item is not guaranteed to appear here
     * immediately.
     */
    fun listChildren(treeUri: String): List<Document>

    /**
     * Creates a document directly inside the picked folder with exactly
     * [displayName] — no name rewriting. Returns the new document's URI.
     * Providers may mint duplicates and may even return the wrong kind of
     * item; callers must verify the result before using it.
     */
    fun createDocument(treeUri: String, mimeType: String, displayName: String): String?

    /** One document by URI, or null when it no longer exists. */
    fun queryDocument(documentUri: String): Document?

    /**
     * Returns whether [documentUri] belongs to the picked folder [treeUri].
     *
     * Document providers (notably Google Drive) answer [queryDocument] for
     * any previously granted document URI regardless of which tree is
     * currently picked, so the remembered-URI fallback must verify tree
     * membership before adopting a cached URI (H2/T3).
     */
    fun isDocumentInTree(treeUri: String, documentUri: String): Boolean

    fun openInputStream(documentUri: String): InputStream?

    fun openOutputStream(documentUri: String): OutputStream?

    /** Best-effort delete; returns whether the provider says it happened. */
    fun deleteDocument(documentUri: String): Boolean

    companion object {
        const val MIME_TYPE_DIR = "vnd.android.document/directory"
    }
}

/** [SyncDocumentProvider] over the real [DocumentsContract] / ContentResolver. */
@Inject
class DocumentsContractSyncDocumentProvider(
    private val context: Context,
) : SyncDocumentProvider {

    private val resolver get() = context.contentResolver

    override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document? {
        val tree = treeUri.toUri()
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        return queryDocument(documentUri.toString())
    }

    override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> {
        val tree = treeUri.toUri()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val result = mutableListOf<SyncDocumentProvider.Document>()
        resolver.query(childrenUri, PROJECTION, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.stringOrNull(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    ?: continue
                result += SyncDocumentProvider.Document(
                    uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId).toString(),
                    displayName = cursor.stringOrNull(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    ).orEmpty(),
                    mimeType = cursor.stringOrNull(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        .orEmpty(),
                    lastModified = cursor.longOrZero(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                )
            }
        }
        return result
    }

    override fun createDocument(treeUri: String, mimeType: String, displayName: String): String? {
        val tree = treeUri.toUri()
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        return DocumentsContract.createDocument(resolver, parentUri, mimeType, displayName)
            ?.toString()
    }

    override fun queryDocument(documentUri: String): SyncDocumentProvider.Document? {
        val uri = documentUri.toUri()
        resolver.query(uri, PROJECTION, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            return SyncDocumentProvider.Document(
                uri = uri.toString(),
                displayName = cursor.stringOrNull(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    .orEmpty(),
                mimeType = cursor.stringOrNull(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    .orEmpty(),
                lastModified = cursor.longOrZero(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            )
        }
        return null
    }

    override fun isDocumentInTree(treeUri: String, documentUri: String): Boolean {
        val tree = treeUri.toUri()
        val doc = documentUri.toUri()
        if (tree.authority != doc.authority) return false
        if (!DocumentsContract.isTreeUri(tree) || !DocumentsContract.isTreeUri(doc)) return false
        val treeDocId = try {
            DocumentsContract.getTreeDocumentId(tree)
        } catch (_: Exception) {
            return false
        }
        val docTreeId = try {
            DocumentsContract.getTreeDocumentId(doc)
        } catch (_: Exception) {
            return false
        }
        if (docTreeId != treeDocId) return false
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, treeDocId)
        // isChildDocument is API 29+ and there is no public membership API
        // before that, so on API 26–28 the authority and tree document ID
        // checks above are the membership evidence — the same fallback used
        // below for providers that do not implement isChildDocument.
        // Operational failures (anything other than
        // UnsupportedOperationException) propagate to the caller: a failed
        // membership check is indeterminate, not evidence that the document
        // is absent, and the store turns it into an Unavailable result
        // instead of forgetting the remembered URI.
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                DocumentsContract.isChildDocument(resolver, parentUri, doc)
            } else {
                true
            }
        } catch (_: UnsupportedOperationException) {
            // Some SAF providers do not implement isChildDocument; the matching
            // tree authority and tree document ID still confirm the URI was
            // constructed under this picked tree.
            true
        }
    }

    override fun openInputStream(documentUri: String): InputStream? =
        resolver.openInputStream(documentUri.toUri())

    override fun openOutputStream(documentUri: String): OutputStream? {
        val uri = documentUri.toUri()
        // "wt" asks the provider to truncate; not every provider accepts the
        // mode, so fall back to a plain write stream. The store's read-back
        // verification catches a provider that leaves stale bytes behind.
        return try {
            resolver.openOutputStream(uri, "wt")
        } catch (e: Exception) {
            resolver.openOutputStream(uri)
        }
    }

    override fun deleteDocument(documentUri: String): Boolean =
        DocumentsContract.deleteDocument(resolver, documentUri.toUri())

    private fun Cursor.stringOrNull(column: String): String? {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getString(index) else null
    }

    private fun Cursor.longOrZero(column: String): Long {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getLong(index) else 0L
    }

    private companion object {
        val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    }
}
