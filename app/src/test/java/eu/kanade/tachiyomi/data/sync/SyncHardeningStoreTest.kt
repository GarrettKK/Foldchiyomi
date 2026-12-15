package eu.kanade.tachiyomi.data.sync

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Sync-hardening slice, Phase 1 (test-first): the store/codec level.
 *
 * H1 — mixed-version unknown-field stripping. A writer whose model lacks a
 * field drops that field from the shared file on its next write (verified
 * at the tags: v1.8.13's SyncChapterEntry has no `bookmark`, so a 1.8.13
 * write strips it — local data safe, field self-heals on the newer
 * device's next publish). The same mechanism applies in the other
 * direction: THIS build strips any field IT doesn't know on a
 * decode→encode round trip. A field this build doesn't know must survive
 * a pass on this device, or every future additive field (starting with
 * `bookmarkUpdatedAt`) is one old-device write away from being lost.
 *
 * H2/T3 — SAF provider isolation (Lemmy's brief #9, test T3). The store's
 * remembered-URI fallback validates only the document's name and type,
 * never its membership in the currently picked tree. Drive document URIs
 * are globally queryable, so a remembered URI from folder A — e.g.
 * repopulated by a late A resolve after the picker cleared it — is adopted
 * wholesale by a folder-B read or write whose listing is empty or lagging.
 * Folder B must never resolve, open, overwrite or adopt folder A's file.
 */
class SyncHardeningStoreTest {

    // region H1

    @Test
    fun `H1 - unknown fields survive a decode-encode round trip`() {
        // A file as a NEWER build would write it: the chapter entry carries
        // bookmarkUpdatedAt (the field the bookmark fix adds), a manga
        // entry carries an unknown field of its own, and the file carries
        // an unknown top-level key.
        val raw = """
            {
              "version": 2,
              "chapters": [
                {
                  "mangaId": 1,
                  "url": "c1",
                  "read": true,
                  "lastPageRead": 3,
                  "readAt": "2026-12-01T10:00:00Z",
                  "bookmark": true,
                  "bookmarkUpdatedAt": "2026-12-03T10:00:00Z"
                }
              ],
              "manga": [
                {
                  "sourceId": 5,
                  "url": "book-1",
                  "title": "Book",
                  "favoriteAt": 1764540000000,
                  "futureRank": 7
                }
              ],
              "categories": [],
              "tombstones": [],
              "futureTopLevel": { "x": 1 }
            }
        """.trimIndent()

        val parsed = SyncFileCodec.decode(raw)
        check(parsed is SyncFileCodec.ParseResult.Ok) { "Expected Ok, got $parsed" }
        // The known fields decode as themselves — the unknown ones are the point.
        parsed.data.chapters.single().bookmark shouldBe true

        val reEncoded = SyncFileCodec.encode(parsed.data)

        reEncoded shouldContain "bookmarkUpdatedAt"
        reEncoded shouldContain "futureRank"
        reEncoded shouldContain "futureTopLevel"
    }

    // endregion

    // region H2 / T3

    @Test
    fun `T3 - a read in folder B never adopts folder A's remembered file`() = runTest {
        val provider = TwoTreeProvider()
        val fileA = provider.seed(TREE_A, SyncFileStore.FILE_NAME, "A-CONTENT")
        // Folder B is picked; the remembered URI still points at A's file
        // (a late A resolve repopulated it after the picker cleared it).
        // B's listing is empty, so the remembered URI gets its say.
        val preferences = syncPreferences(TREE_B).also { it.syncFileUri.set(fileA.uri) }
        val store = SafSyncFileStore(preferences, provider)

        store.read() shouldBe SyncFileStore.ReadResult.NotFound
    }

    @Test
    fun `T3 - a write in folder B creates in B and leaves folder A's file untouched`() = runTest {
        val provider = TwoTreeProvider()
        val fileA = provider.seed(TREE_A, SyncFileStore.FILE_NAME, "A-CONTENT")
        val preferences = syncPreferences(TREE_B).also { it.syncFileUri.set(fileA.uri) }
        val store = SafSyncFileStore(preferences, provider)

        store.write("B-NEW") shouldBe true

        fileA.bytes.decodeToString() shouldBe "A-CONTENT"
        val inB = provider.items.filter { it.tree == TREE_B }
        inB.size shouldBe 1
        inB.single().bytes.decodeToString() shouldBe "B-NEW"
    }

    @Test
    fun `T3 control - same-tree remembered URI still resolves while the listing lags`() = runTest {
        val provider = TwoTreeProvider()
        val fileA = provider.seed(TREE_A, SyncFileStore.FILE_NAME, "A-CONTENT")
        // The just-created case the fallback exists for: A's own listing
        // has not caught up, but A's remembered URI is valid and same-tree.
        provider.listingLagTrees += TREE_A
        val preferences = syncPreferences(TREE_A).also { it.syncFileUri.set(fileA.uri) }
        val store = SafSyncFileStore(preferences, provider)

        store.read() shouldBe SyncFileStore.ReadResult.Content("A-CONTENT")
    }

    // endregion

    // region Fixtures

    private fun syncPreferences(treeUri: String): SyncPreferences =
        SyncPreferences(InMemoryPreferenceStore()).also {
            it.syncFolderUri.set(treeUri)
        }

    /**
     * A provider with two independent trees. Listings are per-tree, but
     * documents are globally queryable by URI — the Drive behaviour the
     * remembered-URI fallback has to defend against.
     */
    private class TwoTreeProvider : SyncDocumentProvider {

        class Item(
            val tree: String,
            val uri: String,
            val displayName: String,
            val mimeType: String,
            val lastModified: Long,
            var bytes: ByteArray = ByteArray(0),
        ) {
            fun toDocument(): SyncDocumentProvider.Document =
                SyncDocumentProvider.Document(uri, displayName, mimeType, lastModified)
        }

        val items = mutableListOf<Item>()
        val listingLagTrees = mutableSetOf<String>()

        private var nextId = 1
        private var clock = 1_000L

        fun seed(tree: String, displayName: String, content: String): Item {
            val item = Item(
                tree = tree,
                uri = "doc://${nextId++}",
                displayName = displayName,
                mimeType = "application/json",
                lastModified = ++clock,
                bytes = content.encodeToByteArray(),
            )
            items += item
            return item
        }

        override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document =
            SyncDocumentProvider.Document(treeUri, "picked folder", SyncDocumentProvider.MIME_TYPE_DIR, 0)

        override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> {
            if (treeUri in listingLagTrees) return emptyList()
            return items.filter { it.tree == treeUri }.map { it.toDocument() }
        }

        override fun createDocument(
            treeUri: String,
            mimeType: String,
            displayName: String,
        ): String {
            val item = Item(
                tree = treeUri,
                uri = "doc://${nextId++}",
                displayName = displayName,
                mimeType = mimeType,
                lastModified = ++clock,
            )
            items += item
            return item.uri
        }

        override fun queryDocument(documentUri: String): SyncDocumentProvider.Document? =
            items.firstOrNull { it.uri == documentUri }?.toDocument()

        override fun isDocumentInTree(treeUri: String, documentUri: String): Boolean =
            items.any { it.tree == treeUri && it.uri == documentUri }

        override fun openInputStream(documentUri: String): InputStream? {
            val item = items.firstOrNull { it.uri == documentUri } ?: return null
            return ByteArrayInputStream(item.bytes)
        }

        override fun openOutputStream(documentUri: String): OutputStream? {
            val item = items.firstOrNull { it.uri == documentUri } ?: return null
            return object : ByteArrayOutputStream() {
                override fun close() {
                    item.bytes = toByteArray()
                    super.close()
                }
            }
        }

        override fun deleteDocument(documentUri: String): Boolean =
            items.removeAll { it.uri == documentUri }
    }

    private companion object {
        const val TREE_A = "tree://folder-a"
        const val TREE_B = "tree://folder-b"
    }
}
