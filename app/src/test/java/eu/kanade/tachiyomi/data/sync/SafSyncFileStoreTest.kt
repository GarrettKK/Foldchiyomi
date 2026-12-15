package eu.kanade.tachiyomi.data.sync

import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * [SafSyncFileStore] against a fake provider that reproduces the Google
 * Drive behaviours that broke S1 (see builds/sync-drive-fix/brief.md):
 *
 * - `createDocument` ALWAYS mints a new item — duplicate display names are
 *   allowed, nothing is reused.
 * - A create carrying a base name with no extension plus a known MIME type
 *   comes back as a DIRECTORY (what UniFile's extension-stripping create
 *   produced against Drive: the empty "inkcurl-sync" folders).
 * - Child listings lag: a just-created item is invisible to `listChildren`
 *   until [FakeDriveProvider.flushListings], though `queryDocument` sees it.
 * - Opening a stream on a directory throws.
 *
 * The original S1 suite faked the [SyncFileStore] interface itself, so this
 * layer — the one that actually broke — had no coverage. These tests pin it.
 */
class SafSyncFileStoreTest {

    @Test
    fun `first write creates exactly one file with the full name and verified contents`() = runTest {
        val provider = FakeDriveProvider()
        val preferences = syncPreferences()
        val store = SafSyncFileStore(preferences, provider)

        store.write("hello sync") shouldBe true

        provider.allItems.size shouldBe 1
        val item = provider.allItems.single()
        item.displayName shouldBe SyncFileStore.FILE_NAME
        item.isDirectory shouldBe false
        item.bytes.decodeToString() shouldBe "hello sync"
        preferences.syncFileUri.get() shouldBe item.uri
    }

    @Test
    fun `ten consecutive writes create zero additional items and zero directories`() = runTest {
        val provider = FakeDriveProvider()
        val store = SafSyncFileStore(syncPreferences(), provider)

        repeat(10) { i ->
            store.write("payload $i") shouldBe true
            // Even once listings catch up mid-sequence, nothing new may appear.
            if (i == 4) provider.flushListings()
        }

        provider.allItems.size shouldBe 1
        provider.allItems.count { it.isDirectory } shouldBe 0
        provider.allItems.single().bytes.decodeToString() shouldBe "payload 9"
    }

    @Test
    fun `write then read round trip returns the written text`() = runTest {
        val provider = FakeDriveProvider()
        val preferences = syncPreferences()
        val store = SafSyncFileStore(preferences, provider)

        store.read() shouldBe SyncFileStore.ReadResult.NotFound

        store.write("{ \"chapters\": [] }") shouldBe true
        store.read() shouldBe SyncFileStore.ReadResult.Content("{ \"chapters\": [] }")

        // A fresh store over the same preferences + provider (app restart)
        // still finds the file — via the remembered URI while the listing
        // still lags, and via the listing once it catches up.
        val restarted = SafSyncFileStore(preferences, provider)
        restarted.read() shouldBe SyncFileStore.ReadResult.Content("{ \"chapters\": [] }")
        provider.flushListings()
        preferences.syncFileUri.set("")
        restarted.read() shouldBe SyncFileStore.ReadResult.Content("{ \"chapters\": [] }")
    }

    @Test
    fun `worst case - provider mints a directory anyway - write fails and does not write into it or mint repeatedly`() =
        runTest {
            val provider = FakeDriveProvider()
            provider.forceDirectoryOnCreate = true
            val store = SafSyncFileStore(syncPreferences(), provider)

            repeat(3) {
                store.write("payload") shouldBe false
            }

            // One create per attempt (no minting loop inside a write), and
            // each mis-minted directory was cleaned up again — nothing was
            // written into a folder and no litter is left behind.
            provider.createCount shouldBe 3
            provider.allItems shouldBe emptyList()
        }

    @Test
    fun `pre-existing duplicates resolve to the most recently modified and stay stable across writes`() =
        runTest {
            val provider = FakeDriveProvider()
            val older = provider.seedFile(SyncFileStore.FILE_NAME, "old", lastModified = 100)
            val newer = provider.seedFile(SyncFileStore.FILE_NAME, "newer", lastModified = 200)
            val preferences = syncPreferences()
            val store = SafSyncFileStore(preferences, provider)

            store.read() shouldBe SyncFileStore.ReadResult.Content("newer")
            preferences.syncFileUri.get() shouldBe newer.uri

            store.write("fresh") shouldBe true
            provider.allItems.size shouldBe 2
            newer.bytes.decodeToString() shouldBe "fresh"
            older.bytes.decodeToString() shouldBe "old"
        }

    @Test
    fun `remembered URI pointing at the older duplicate loses to the newer file in the listing`() =
        runTest {
            val provider = FakeDriveProvider()
            val older = provider.seedFile(SyncFileStore.FILE_NAME, "old", lastModified = 100)
            val newer = provider.seedFile(SyncFileStore.FILE_NAME, "newer", lastModified = 200)
            val preferences = syncPreferences()
            // The device remembers the OLDER duplicate — e.g. it created
            // that file before the other device's file existed. Remembered-
            // first resolution would keep it on the old file forever.
            preferences.syncFileUri.set(older.uri)
            val store = SafSyncFileStore(preferences, provider)

            store.read() shouldBe SyncFileStore.ReadResult.Content("newer")
            preferences.syncFileUri.get() shouldBe newer.uri
        }

    @Test
    fun `two devices with different remembered files converge on the same file`() = runTest {
        val provider = FakeDriveProvider()
        val fileA = provider.seedFile(SyncFileStore.FILE_NAME, "a", lastModified = 100)
        val fileB = provider.seedFile(SyncFileStore.FILE_NAME, "b", lastModified = 200)
        // Two devices (separate preference stores) sharing one folder,
        // each remembering the file it created — the live split-brain.
        val preferencesA = syncPreferences().also { it.syncFileUri.set(fileA.uri) }
        val preferencesB = syncPreferences().also { it.syncFileUri.set(fileB.uri) }
        val storeA = SafSyncFileStore(preferencesA, provider)
        val storeB = SafSyncFileStore(preferencesB, provider)

        // A read+write cycle each: both must land on fileB (the newer),
        // and no third file may be minted along the way.
        storeA.read() shouldBe SyncFileStore.ReadResult.Content("b")
        storeA.write("from A") shouldBe true
        storeB.read() shouldBe SyncFileStore.ReadResult.Content("from A")
        storeB.write("from B") shouldBe true

        preferencesA.syncFileUri.get() shouldBe fileB.uri
        preferencesB.syncFileUri.get() shouldBe fileB.uri
        provider.allItems.size shouldBe 2
        fileB.bytes.decodeToString() shouldBe "from B"
        fileA.bytes.decodeToString() shouldBe "a"
    }

    @Test
    fun `simultaneous writers converge - loser re-syncs and the final file holds the union of both writes`() =
        runTest {
            val provider = FakeDriveProvider()
            val base = SyncFileData(
                chapters = listOf(
                    SyncChapterEntry(1, "shared", read = true, lastPageRead = 3, readAt = T_OLD),
                ),
            )
            val baseText = SyncFileCodec.encode(base)
            provider.seedFile(SyncFileStore.FILE_NAME, baseText, lastModified = 100)

            val storeA = SafSyncFileStore(syncPreferences(), provider)
            val storeB = SafSyncFileStore(syncPreferences(), provider)

            // Both devices read the same starting file before either writes:
            // the interleaving two near-simultaneous sync passes produce.
            storeA.read() shouldBe SyncFileStore.ReadResult.Content(baseText)
            storeB.read() shouldBe SyncFileStore.ReadResult.Content(baseText)

            // Each side merges the base with its own new chapter state and
            // writes a complete file. B's write lands second, so at the file
            // level it clobbers A's — the store layer cannot prevent that,
            // and this test does not pretend otherwise.
            val stateA = SyncFileData(
                chapters = base.chapters + SyncChapterEntry(
                    mangaId = 1,
                    url = "from-a",
                    read = true,
                    lastPageRead = 8,
                    readAt = T_A,
                ),
            )
            val stateB = SyncFileData(
                chapters = base.chapters + SyncChapterEntry(
                    mangaId = 1,
                    url = "from-b",
                    read = false,
                    lastPageRead = 5,
                    readAt = T_B,
                    bookmark = true,
                ),
            )
            storeA.write(SyncFileCodec.encode(stateA)) shouldBe true
            storeB.write(SyncFileCodec.encode(stateB)) shouldBe true

            val clobbered = decode((storeA.read() as SyncFileStore.ReadResult.Content).text)
            clobbered.chapters.map { it.url } shouldBe listOf("shared", "from-b")

            // The loser (A) re-runs a full sync cycle — read, merge its own
            // state with what the file now holds, write the merged result —
            // and the union of both writes lands in the file. Nothing was
            // lost permanently; convergence cost one extra pass.
            val current = decode((storeA.read() as SyncFileStore.ReadResult.Content).text)
            val union = SyncMerger.merge(stateA.chapters, current.chapters)
            storeA.write(SyncFileCodec.encode(SyncFileData(chapters = union))) shouldBe true

            val final = decode((storeB.read() as SyncFileStore.ReadResult.Content).text)
            final.chapters shouldBe listOf(
                SyncChapterEntry(1, "from-a", read = true, lastPageRead = 8, readAt = T_A),
                SyncChapterEntry(1, "from-b", read = false, lastPageRead = 5, readAt = T_B, bookmark = true),
                SyncChapterEntry(1, "shared", read = true, lastPageRead = 3, readAt = T_OLD),
            )
            // The whole race played out in the one file: no duplicates minted.
            provider.allItems.size shouldBe 1
        }

    @Test
    fun `empty listing falls back to a still-valid remembered URI - the post-create lag case`() =
        runTest {
            val provider = FakeDriveProvider()
            // A file the provider has created but whose listing has not
            // caught up: queryDocument sees it, listChildren does not.
            val createdUri = provider.createDocument(
                TREE_URI,
                "application/json",
                SyncFileStore.FILE_NAME,
            )!!
            provider.openOutputStream(createdUri)!!.use { it.write("lagged".encodeToByteArray()) }
            val preferences = syncPreferences().also { it.syncFileUri.set(createdUri) }
            val store = SafSyncFileStore(preferences, provider)

            store.read() shouldBe SyncFileStore.ReadResult.Content("lagged")
            provider.allItems.size shouldBe 1
        }

    @Test
    fun `a write the provider corrupts is reported as failure, not success`() = runTest {
        val provider = FakeDriveProvider()
        provider.corruptWrites = true
        val store = SafSyncFileStore(syncPreferences(), provider)

        store.write("payload") shouldBe false
    }

    @Test
    fun `no folder configured degrades without touching the provider`() = runTest {
        val provider = FakeDriveProvider()
        val preferences = SyncPreferences(InMemoryPreferenceStore())
        val store = SafSyncFileStore(preferences, provider)

        store.read() shouldBe SyncFileStore.ReadResult.NoFolder
        store.write("payload") shouldBe false
        provider.createCount shouldBe 0
        provider.allItems shouldBe emptyList()
    }

    @Test
    fun `unreachable folder reports Unavailable and fails writes`() = runTest {
        val provider = FakeDriveProvider()
        provider.treeReachable = false
        val store = SafSyncFileStore(syncPreferences(), provider)

        store.read() shouldBe SyncFileStore.ReadResult.Unavailable
        store.write("payload") shouldBe false
        provider.allItems shouldBe emptyList()
    }

    private fun syncPreferences(): SyncPreferences =
        SyncPreferences(InMemoryPreferenceStore()).also {
            it.syncFolderUri.set(TREE_URI)
        }

    private fun decode(text: String): SyncFileData {
        val result = SyncFileCodec.decode(text)
        check(result is SyncFileCodec.ParseResult.Ok) { "Expected a parseable sync file, got $result" }
        return result.data
    }

    private class FakeDriveProvider : SyncDocumentProvider {

        class Item(
            val uri: String,
            val displayName: String,
            val mimeType: String,
            val lastModified: Long,
            var bytes: ByteArray = ByteArray(0),
        ) {
            val isDirectory: Boolean get() = mimeType == SyncDocumentProvider.MIME_TYPE_DIR

            fun toDocument(): SyncDocumentProvider.Document =
                SyncDocumentProvider.Document(uri, displayName, mimeType, lastModified)
        }

        /** Every item ever minted and not deleted, listed or not. */
        val allItems = mutableListOf<Item>()
        private val listedItems = mutableListOf<Item>()
        private val pendingListing = mutableListOf<Item>()

        var treeReachable = true
        var forceDirectoryOnCreate = false
        var corruptWrites = false
        var createCount = 0
            private set

        private var nextId = 1
        private var clock = 1_000L

        fun seedFile(displayName: String, content: String, lastModified: Long): Item {
            val item = Item(
                uri = "doc://${nextId++}",
                displayName = displayName,
                mimeType = "application/json",
                lastModified = lastModified,
                bytes = content.encodeToByteArray(),
            )
            allItems += item
            listedItems += item
            return item
        }

        /** Makes created-but-unlisted items visible to [listChildren]. */
        fun flushListings() {
            listedItems += pendingListing
            pendingListing.clear()
        }

        override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document? =
            if (treeReachable) {
                SyncDocumentProvider.Document(treeUri, "picked folder", SyncDocumentProvider.MIME_TYPE_DIR, 0)
            } else {
                null
            }

        override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> =
            listedItems.map { it.toDocument() }

        override fun createDocument(
            treeUri: String,
            mimeType: String,
            displayName: String,
        ): String? {
            createCount++
            // Drive behaviour: a base name without an extension, created
            // with a known MIME type, comes back as a folder.
            val asDirectory = forceDirectoryOnCreate ||
                (!displayName.contains('.') && mimeType != "application/octet-stream")
            val item = Item(
                uri = "doc://${nextId++}",
                displayName = displayName,
                mimeType = if (asDirectory) SyncDocumentProvider.MIME_TYPE_DIR else mimeType,
                lastModified = ++clock,
            )
            allItems += item
            pendingListing += item
            return item.uri
        }

        override fun queryDocument(documentUri: String): SyncDocumentProvider.Document? =
            allItems.firstOrNull { it.uri == documentUri }?.toDocument()

        override fun isDocumentInTree(treeUri: String, documentUri: String): Boolean =
            allItems.any { it.uri == documentUri }

        override fun openInputStream(documentUri: String): InputStream? {
            val item = allItems.firstOrNull { it.uri == documentUri } ?: return null
            if (item.isDirectory) throw FileNotFoundException("Is a directory: $documentUri")
            return ByteArrayInputStream(item.bytes)
        }

        override fun openOutputStream(documentUri: String): OutputStream? {
            val item = allItems.firstOrNull { it.uri == documentUri } ?: return null
            if (item.isDirectory) throw FileNotFoundException("Is a directory: $documentUri")
            return object : ByteArrayOutputStream() {
                override fun close() {
                    val written = toByteArray()
                    item.bytes = if (corruptWrites) written + byteArrayOf(0) else written
                    super.close()
                }
            }
        }

        override fun deleteDocument(documentUri: String): Boolean {
            val item = allItems.firstOrNull { it.uri == documentUri } ?: return false
            allItems -= item
            listedItems -= item
            pendingListing -= item
            return true
        }
    }

    private companion object {
        const val TREE_URI = "tree://picked-folder"
        const val T_OLD = "2026-11-30T10:00:00Z"
        const val T_A = "2026-12-01T10:00:00Z"
        const val T_B = "2026-12-01T11:00:00Z"
    }
}
