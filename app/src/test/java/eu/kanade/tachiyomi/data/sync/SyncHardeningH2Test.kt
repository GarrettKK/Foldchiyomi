package eu.kanade.tachiyomi.data.sync

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Sync-hardening slice, H2 (folder/session identity): the two mechanisms
 * behind Manager T1 in [SyncHardeningManagerTest], pinned at the level
 * that owns each.
 *
 * Store: a conditional write is bound to the folder its `expected` read
 * came from, so a folder picked mid-pass cannot redirect the write; a
 * fresh read in the new folder re-binds the next write.
 *
 * Manager: a sync session is bound to the folder picked when it started;
 * a folder switch between retry attempts aborts the retries instead of
 * re-reading the new folder and writing the old session's merge into it.
 */
class SyncHardeningH2Test {

    // region Store — the conditional write stays in the read's folder

    @Test
    fun `H2 store - a conditional write lands in the folder its read came from after a switch`() = runTest {
        val provider = TwoTreeProvider()
        provider.seed(TREE_A, "A-CONTENT")
        val preferences = syncPreferences(TREE_A)
        val store = SafSyncFileStore(preferences, provider)
        val expected = store.read()
        expected shouldBe SyncFileStore.ReadResult.Content("A-CONTENT")

        // The picker flow: a new folder, the old file URI forgotten.
        preferences.syncFolderUri.set(TREE_B)
        preferences.syncFileUri.set("")

        store.writeIfUnchanged("A-MERGED", expected) shouldBe SyncFileStore.WriteResult.Written

        provider.bytes(TREE_A) shouldBe "A-MERGED"
        provider.bytes(TREE_B) shouldBe null
    }

    @Test
    fun `H2 store control - a fresh read in the new folder re-binds the next conditional write`() = runTest {
        val provider = TwoTreeProvider()
        provider.seed(TREE_A, "A-CONTENT")
        val preferences = syncPreferences(TREE_A)
        val store = SafSyncFileStore(preferences, provider)
        store.read() shouldBe SyncFileStore.ReadResult.Content("A-CONTENT")

        preferences.syncFolderUri.set(TREE_B)
        preferences.syncFileUri.set("")

        val expectedB = store.read()
        expectedB shouldBe SyncFileStore.ReadResult.NotFound

        store.writeIfUnchanged("B-FIRST", expectedB) shouldBe SyncFileStore.WriteResult.Written

        provider.bytes(TREE_B) shouldBe "B-FIRST"
        provider.bytes(TREE_A) shouldBe "A-CONTENT"
    }

    // endregion

    // region Manager — a folder switch aborts in-flight retries

    @Test
    fun `H2 manager - a folder switch between attempts aborts the retries`() = runTest {
        val preferences = syncPreferences(TREE_A)
        val store = ConflictingStore(
            onWriteAttempt = {
                // The picker flow, mid-session: new folder, old file forgotten.
                preferences.syncFolderUri.set(TREE_B)
                preferences.syncFileUri.set("")
            },
        )
        val manager = manager(preferences, store, backgroundScope)

        manager.syncNow() shouldBe SyncManager.Outcome.FAILED

        // One read and one refused write: the second attempt never ran,
        // so nothing was re-read from — or written to — the new folder.
        store.readCount shouldBe 1
        store.writeCount shouldBe 1
    }

    @Test
    fun `H2 manager control - without a switch the bounded retries all run`() = runTest {
        val preferences = syncPreferences(TREE_A)
        val store = ConflictingStore()
        val manager = manager(preferences, store, backgroundScope)

        manager.syncNow() shouldBe SyncManager.Outcome.FAILED

        store.readCount shouldBe 3
        store.writeCount shouldBe 3
    }

    // endregion

    // region Fixtures

    private fun syncPreferences(treeUri: String): SyncPreferences =
        SyncPreferences(InMemoryPreferenceStore()).also {
            it.syncFolderUri.set(treeUri)
        }

    private fun manager(
        preferences: SyncPreferences,
        store: SyncFileStore,
        appScope: CoroutineScope,
    ): SyncManager {
        val mangaRepository = mockk<MangaRepository> {
            coEvery { getLibraryManga() } returns emptyList()
            coEvery { getReadMangaNotInLibrary() } returns emptyList()
        }
        return SyncManager(
            chapterRepository = mockk<ChapterRepository>(relaxed = true),
            historyRepository = mockk<HistoryRepository>(relaxed = true),
            mangaRepository = mangaRepository,
            categoryRepository = FakeCategoryRepository(),
            sourceManager = FakeSourceManager(),
            stubSourceRepository = FakeStubSourceRepository(),
            publishedStore = InMemoryPublishedStore(),
            fileStore = store,
            preferences = preferences,
            appScope = appScope,
            layoutPreferences = emptyLayoutPreferences(),
        )
    }

    /** A store whose file always changes under the write: every conditional write conflicts. */
    private class ConflictingStore(
        private val onWriteAttempt: () -> Unit = {},
    ) : SyncFileStore {
        var readCount = 0
            private set
        var writeCount = 0
            private set

        private val text = SyncFileCodec.encode(SyncFileData())

        override suspend fun read(): SyncFileStore.ReadResult {
            readCount++
            return SyncFileStore.ReadResult.Content(text)
        }

        override suspend fun write(text: String): Boolean = true

        override suspend fun writeIfUnchanged(
            text: String,
            expected: SyncFileStore.ReadResult,
        ): SyncFileStore.WriteResult {
            writeCount++
            onWriteAttempt()
            return SyncFileStore.WriteResult.Conflict
        }
    }

    /**
     * A provider with two independent trees, one sync file per tree at
     * most. Listings are per-tree; documents are queryable by URI.
     */
    private class TwoTreeProvider : SyncDocumentProvider {

        private class Item(val tree: String, val uri: String, var bytes: ByteArray)

        private val items = mutableListOf<Item>()
        private var nextId = 1

        fun seed(tree: String, content: String) {
            items += Item(tree, "doc://${nextId++}", content.encodeToByteArray())
        }

        fun bytes(tree: String): String? =
            items.firstOrNull { it.tree == tree }?.bytes?.decodeToString()

        private fun document(item: Item): SyncDocumentProvider.Document =
            SyncDocumentProvider.Document(
                uri = item.uri,
                displayName = SyncFileStore.FILE_NAME,
                mimeType = "application/json",
                lastModified = 1L,
            )

        override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document =
            SyncDocumentProvider.Document(treeUri, "picked folder", SyncDocumentProvider.MIME_TYPE_DIR, 0L)

        override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> =
            items.filter { it.tree == treeUri }.map { document(it) }

        override fun createDocument(treeUri: String, mimeType: String, displayName: String): String {
            val item = Item(treeUri, "doc://${nextId++}", ByteArray(0))
            items += item
            return item.uri
        }

        override fun queryDocument(documentUri: String): SyncDocumentProvider.Document? =
            items.firstOrNull { it.uri == documentUri }?.let { document(it) }

        override fun isDocumentInTree(treeUri: String, documentUri: String): Boolean =
            items.any { it.tree == treeUri && it.uri == documentUri }

        override fun openInputStream(documentUri: String): InputStream? =
            items.firstOrNull { it.uri == documentUri }?.let { ByteArrayInputStream(it.bytes) }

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

    // endregion
}
