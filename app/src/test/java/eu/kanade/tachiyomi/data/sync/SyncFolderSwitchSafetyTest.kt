package eu.kanade.tachiyomi.data.sync

import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaUserEdits
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Additional folder-switch sync safety verification tests (#qtqhsj):
 * - Normal same-folder resume across process restart
 * - Folder-bound published record & restore reseed isolation on restart
 * - Late A resolve cannot repopulate syncFileUri after switching to B
 * - Revoked access during switch preserves local progress
 * - Offline write failure + recovery preserves local progress
 * - Mid-save folder switch does not stamp old outcome onto new folder status
 */
class SyncFolderSwitchSafetyTest {

    @Test
    fun `same-folder restart keeps folder-bound published record and mints legitimate removal`() = runTest {
        val provider = DisposableTwoTreeProvider()
        val preferences = syncPreferences(TREE_A)
        val published = InMemoryPublishedStore()
        val device = SyntheticDevice(
            provider = provider,
            preferences = preferences,
            publishedStore = published,
            books = listOf(book(id = 1, url = "series-1", favoriteAt = FAV)),
            appScope = backgroundScope,
        )

        device.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
        published.state.folderUri shouldBe TREE_A

        // Simulate process restart against the same folder A and remove the book.
        val restarted = device.newManager()
        device.mangaRepo.books[1] = device.mangaRepo.books.getValue(1).copy(favoriteAt = null)
        restarted.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        val fileA = provider.decoded(TREE_A)
        fileA.manga shouldBe emptyList()
        fileA.tombstones.map { it.url } shouldBe listOf("series-1")
    }

    @Test
    fun `folder-A bound record and reseed authority do not leak into folder B after crash-restart`() = runTest {
        val provider = DisposableTwoTreeProvider()
        provider.seed(
            TREE_B,
            SyncFileCodec.encode(
                SyncFileData(
                    tombstones = listOf(
                        SyncTombstone(SyncTombstone.Kind.MANGA, sourceId = 5, url = "z", deletedAt = T_OLD_ISO),
                    ),
                ),
            ),
        )
        val preferences = syncPreferences(TREE_A)
        val published = InMemoryPublishedStore()
        val device = SyntheticDevice(
            provider = provider,
            preferences = preferences,
            publishedStore = published,
            books = listOf(
                book(id = 1, url = "a-book", favoriteAt = FAV),
                book(id = 2, url = "z", favoriteAt = FAV_STALE),
            ),
            appScope = backgroundScope,
        )
        device.manager.nowMillis = { RESEED_MS }

        // Publish and reseed under folder A.
        device.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
        device.manager.reseedAfterRestore()
        published.state.folderUri shouldBe TREE_A
        published.state.authoritativeAt shouldBe Instant.ofEpochMilli(RESEED_MS).toString()

        // Switch preference to B without onFolderChanged() completing (simulating process kill),
        // remove a-book locally, and restart a fresh SyncManager on B.
        preferences.syncFolderUri.set(TREE_B)
        preferences.syncFileUri.set("")
        device.mangaRepo.books[1] = device.mangaRepo.books.getValue(1).copy(favoriteAt = null)

        val restarted = device.newManager()
        restarted.nowMillis = { RESEED_MS }
        restarted.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        val fileB = provider.decoded(TREE_B)
        fileB.tombstones.none { it.url == "a-book" } shouldBe true
        fileB.tombstones.any { it.url == "z" } shouldBe true
        fileB.manga.none { it.url == "z" } shouldBe true
        published.state.folderUri shouldBe TREE_B
    }

    @Test
    fun `late resolve on folder A does not repopulate syncFileUri after picker switched to B`() = runTest {
        val provider = DisposableTwoTreeProvider()
        val fileA = provider.seed(TREE_A, "A-BEFORE")
        val preferences = syncPreferences(TREE_A)
        val store = SafSyncFileStore(preferences, provider)

        val expected = store.read()
        expected shouldBe SyncFileStore.ReadResult.Content("A-BEFORE")
        preferences.syncFileUri.get() shouldBe fileA.uri

        // User switches to folder B and picker clears syncFileUri.
        preferences.syncFolderUri.set(TREE_B)
        preferences.syncFileUri.set("")

        // Late conditional write from folder A's pass lands in A without touching B or syncFileUri.
        store.writeIfUnchanged("A-AFTER", expected) shouldBe SyncFileStore.WriteResult.Written

        fileA.bytes.decodeToString() shouldBe "A-AFTER"
        provider.items.none { it.tree == TREE_B } shouldBe true
        preferences.syncFileUri.get() shouldBe ""
    }

    @Test
    fun `revoked access on newly picked folder returns FOLDER_UNAVAILABLE and preserves local progress`() = runTest {
        val provider = DisposableTwoTreeProvider()
        provider.revokedTrees += TREE_B
        val preferences = syncPreferences(TREE_A)
        val device = SyntheticDevice(
            provider = provider,
            preferences = preferences,
            books = listOf(book(id = 1, url = "local-book", favoriteAt = FAV)),
            chapters = listOf(chapter(id = 11, mangaId = 1, url = "ch-1", read = true, page = 42)),
            histories = listOf(history(chapterId = 11, at = Instant.ofEpochMilli(NOW_MS))),
            appScope = backgroundScope,
        )

        device.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // Switch to revoked folder B.
        preferences.syncFolderUri.set(TREE_B)
        preferences.syncFileUri.set("")
        device.manager.onFolderChanged()
        runCurrent()

        device.manager.syncNow() shouldBe SyncManager.Outcome.FOLDER_UNAVAILABLE
        device.mangaRepo.books.getValue(1).favoriteAt shouldBe FAV
        device.chapterRepo.chapters.getValue(11).read shouldBe true
        device.chapterRepo.chapters.getValue(11).lastPageRead shouldBe 42L
    }

    @Test
    fun `offline write failure preserves local progress and recovers cleanly once reachable`() = runTest {
        val provider = DisposableTwoTreeProvider()
        provider.failWritesFor += TREE_A
        val preferences = syncPreferences(TREE_A)
        val published = InMemoryPublishedStore()
        val device = SyntheticDevice(
            provider = provider,
            preferences = preferences,
            publishedStore = published,
            books = listOf(book(id = 1, url = "offline-book", favoriteAt = FAV)),
            chapters = listOf(chapter(id = 11, mangaId = 1, url = "ch-1", read = false, page = 17)),
            appScope = backgroundScope,
        )
        device.manager.nowMillis = { NOW_MS }

        device.manager.syncNow() shouldBe SyncManager.Outcome.FAILED
        published.state shouldBe SyncPublishedState()
        device.chapterRepo.chapters.getValue(11).lastPageRead shouldBe 17L
        // Automatic syncOnOpen respects backoff immediately after failure.
        device.manager.syncOnOpen() shouldBe null

        // Network/provider recovers; explicit syncNow succeeds and publishes progress.
        provider.failWritesFor -= TREE_A
        device.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
        published.state.folderUri shouldBe TREE_A
        provider.decoded(TREE_A).chapters.single { it.url == "ch-1" }.lastPageRead shouldBe 17L
    }

    @Test
    fun `mid-save folder switch does not stamp old folder outcome onto new folder status`() = runTest {
        val provider = DisposableTwoTreeProvider()
        val preferences = syncPreferences(TREE_A)
        val published = GatedStore(SyncPublishedState())
        val device = SyntheticDevice(
            provider = provider,
            preferences = preferences,
            publishedStore = published,
            books = listOf(book(id = 1, url = "book-a", favoriteAt = FAV)),
            appScope = backgroundScope,
        )

        val gate = CompletableDeferred<Unit>()
        published.nextSaveGate = gate
        published.nextSaveEntered = CompletableDeferred()
        val pass = async { device.manager.syncNow() }
        published.nextSaveEntered!!.await()

        // Picker switches to B and clears status line + calls onFolderChanged.
        preferences.syncFolderUri.set(TREE_B)
        preferences.syncFileUri.set("")
        preferences.lastSyncOutcome.set("")
        preferences.lastSyncAt.set(0L)
        device.manager.onFolderChanged()
        runCurrent()

        gate.complete(Unit)
        pass.await()

        published.load() shouldBe SyncPublishedState()
        preferences.lastSyncOutcome.get() shouldBe ""
        preferences.lastSyncAt.get() shouldBe 0L
    }

    // region Fixtures

    private fun syncPreferences(treeUri: String): SyncPreferences =
        SyncPreferences(InMemoryPreferenceStore()).also { it.syncFolderUri.set(treeUri) }

    private fun book(id: Long, url: String, favoriteAt: Long?): Manga =
        Manga.create().copy(id = id, source = 5L, url = url, title = "Book $url", favoriteAt = favoriteAt)

    private fun chapter(
        id: Long,
        mangaId: Long,
        url: String,
        read: Boolean = false,
        page: Long = 0,
    ): Chapter = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        url = url,
        read = read,
        lastPageRead = page,
    )

    private fun history(chapterId: Long, at: Instant): History =
        History.create().copy(chapterId = chapterId, readAt = Date.from(at))

    private class SyntheticDevice(
        private val provider: DisposableTwoTreeProvider,
        private val preferences: SyncPreferences,
        private val publishedStore: SyncPublishedStore = InMemoryPublishedStore(),
        books: List<Manga> = emptyList(),
        chapters: List<Chapter> = emptyList(),
        histories: List<History> = emptyList(),
        private val appScope: CoroutineScope,
    ) {
        val mangaRepo = SimpleMangaRepository(books)
        val chapterRepo = SimpleChapterRepository(chapters)
        private val historyRepo = SimpleHistoryRepository(
            histories = histories,
            mangaIdByChapterId = chapters.associate { it.id to it.mangaId },
        )
        val manager: SyncManager = newManager()

        fun newManager(): SyncManager = SyncManager(
            chapterRepository = chapterRepo,
            historyRepository = historyRepo,
            mangaRepository = mangaRepo,
            categoryRepository = FakeCategoryRepository(),
            sourceManager = FakeSourceManager(),
            stubSourceRepository = FakeStubSourceRepository(),
            publishedStore = publishedStore,
            fileStore = SafSyncFileStore(preferences, provider),
            preferences = preferences,
            appScope = appScope,
            layoutPreferences = emptyLayoutPreferences(),
        )
    }

    private class GatedStore(initial: SyncPublishedState) : SyncPublishedStore {
        private var state: SyncPublishedState = initial
        var nextSaveGate: CompletableDeferred<Unit>? = null
        var nextSaveEntered: CompletableDeferred<Unit>? = null

        override suspend fun load(): SyncPublishedState = state

        override suspend fun save(state: SyncPublishedState) {
            val gate = nextSaveGate
            if (gate != null) {
                nextSaveGate = null
                nextSaveEntered?.complete(Unit)
                gate.await()
            }
            this.state = state
        }

        override suspend fun clear() {
            state = SyncPublishedState()
        }
    }

    private class DisposableTwoTreeProvider : SyncDocumentProvider {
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
        val revokedTrees = mutableSetOf<String>()
        val failWritesFor = mutableSetOf<String>()
        private var nextId = 1
        private var clock = 1_000L

        fun seed(tree: String, content: String): Item {
            val item = Item(
                tree = tree,
                uri = "doc://${nextId++}",
                displayName = SyncFileStore.FILE_NAME,
                mimeType = "application/json",
                lastModified = ++clock,
                bytes = content.encodeToByteArray(),
            )
            items += item
            return item
        }

        fun decoded(tree: String): SyncFileData {
            val item = items.firstOrNull { it.tree == tree } ?: error("No file in $tree")
            val parsed = SyncFileCodec.decode(item.bytes.decodeToString())
            check(parsed is SyncFileCodec.ParseResult.Ok) { "Decode failed: $parsed" }
            return parsed.data
        }

        override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document? =
            if (treeUri in revokedTrees) {
                null
            } else {
                SyncDocumentProvider.Document(treeUri, "disposable", SyncDocumentProvider.MIME_TYPE_DIR, 0)
            }

        override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> =
            items.filter { it.tree == treeUri }.map { it.toDocument() }

        override fun createDocument(treeUri: String, mimeType: String, displayName: String): String {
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

        override fun openInputStream(documentUri: String): InputStream? =
            items.firstOrNull { it.uri == documentUri }?.let { ByteArrayInputStream(it.bytes) }

        override fun openOutputStream(documentUri: String): OutputStream? {
            val item = items.firstOrNull { it.uri == documentUri } ?: return null
            if (item.tree in failWritesFor) return null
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

    private class SimpleMangaRepository(initial: List<Manga>) : MangaRepository {
        val books: MutableMap<Long, Manga> = initial.associateBy { it.id }.toMutableMap()
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1

        override suspend fun getLibraryManga(): List<LibraryManga> =
            books.values.filter { it.favoriteAt != null }.map { manga ->
                LibraryManga(
                    manga = manga,
                    categories = emptyList(),
                    totalChapters = 0,
                    readCount = 0,
                    bookmarkCount = 0,
                    latestUpload = 0,
                    chapterFetchedAt = 0,
                    lastRead = 0,
                )
            }

        override suspend fun getReadMangaNotInLibrary(): List<Manga> = emptyList()
        override suspend fun getMangaById(id: Long): Manga = books.getValue(id)
        override fun getMangaByIdAsFlow(id: Long): Flow<Manga> = emptyFlow()
        override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? =
            books.values.firstOrNull { it.url == url && it.source == sourceId }
        override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> = emptyFlow()
        override suspend fun getFavorites(): List<Manga> = books.values.filter { it.favoriteAt != null }
        override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> = emptyFlow()
        override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> = emptyFlow()
        override suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount> = emptyList()
        override suspend fun getUpcomingManga(
            statuses: Set<Long>,
            excludedCategories: List<Long>,
            includedCategories: List<Long>,
        ): Flow<List<Manga>> = emptyFlow()
        override suspend fun resetViewerFlags(): Boolean = false
        override suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean) = Unit
        override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) = Unit
        override suspend fun getExcludedScanlators(mangaId: Long): Set<String> = emptySet()
        override fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>> = emptyFlow()
        override suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>) = Unit
        override suspend fun update(update: MangaUpdate): Boolean {
            val current = books[update.id] ?: return false
            if (update.isSet(MangaUpdate::favoriteAt)) {
                books[update.id] = current.copy(favoriteAt = update.favoriteAt)
            }
            return true
        }
        override suspend fun updateRemote(update: MangaRemoteUpdate): Boolean = false
        override suspend fun updateUserMetadata(id: Long, edits: MangaUserEdits): Boolean {
            val current = books[id] ?: return false
            books[id] = current.copy(userEdits = edits)
            return true
        }
        override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
            mangaUpdates.forEach { update(it) }
            return true
        }
        override suspend fun insertNetworkManga(manga: List<Manga>): List<Manga> = manga.map { entry ->
            val withId = if (entry.id == 0L) entry.copy(id = nextId++) else entry
            books[withId.id] = withId
            withId
        }
    }

    @Test
    fun `synthetic large-library merge and codec round-trip profile (JVM non-device)`() {
        val now = Instant.ofEpochMilli(NOW_MS)
        val categories = (1..20).map { i ->
            SyncCategoryEntry(name = "Category-$i", order = i.toLong(), flags = 0L, updatedAt = T_OLD_ISO)
        }
        val localBooks = (1..2_000).map { i ->
            SyncLibraryEntry(
                sourceId = 5L,
                sourceName = "SyntheticSource",
                sourceLang = "en",
                url = "/manga/book-$i",
                title = "Synthetic Book $i",
                favoriteAt = FAV - i,
                categories = listOf("Category-${(i % 20) + 1}"),
            )
        }
        val remoteBooks = localBooks.mapIndexed { idx, entry ->
            if (idx % 10 == 0) entry.copy(categories = entry.categories + "Category-1") else entry
        }
        val tombstones = (1..200).map { i ->
            SyncTombstone(
                kind = SyncTombstone.Kind.MANGA,
                sourceId = 5L,
                url = "/manga/deleted-$i",
                deletedAt = T_OLD_ISO,
            )
        }
        val localChapters = (1..10_000).map { i ->
            SyncChapterEntry(
                mangaId = (i % 2_000).toLong() + 1L,
                url = "/ch/$i",
                read = i % 3 == 0,
                lastPageRead = (i % 40).toLong(),
                readAt = T_OLD_ISO,
                bookmark = i % 25 == 0,
            )
        }
        val remoteChapters = localChapters.mapIndexed { idx, ch ->
            if (idx % 5 == 0) ch.copy(lastPageRead = ch.lastPageRead + 1) else ch
        }

        val t0 = System.nanoTime()
        val mergedChapters = SyncMerger.merge(localChapters, remoteChapters)
        val t1 = System.nanoTime()
        val mergedLibrary = SyncMerger.mergeLibrary(
            localManga = localBooks,
            localCategories = categories,
            remoteManga = remoteBooks,
            remoteCategories = categories,
            remoteTombstones = tombstones,
            published = SyncPublishedState(folderUri = TREE_A),
            now = now,
        )
        val t2 = System.nanoTime()
        val data = SyncFileData(
            chapters = mergedChapters,
            manga = mergedLibrary.manga,
            categories = mergedLibrary.categories,
            tombstones = mergedLibrary.tombstones,
        )
        val encoded = SyncFileCodec.encode(data)
        val t3 = System.nanoTime()
        val decoded = SyncFileCodec.decode(encoded)
        val t4 = System.nanoTime()

        check(decoded is SyncFileCodec.ParseResult.Ok) { "Expected Ok, got $decoded" }
        decoded.data.manga.size shouldBe 2_000
        decoded.data.chapters.size shouldBe 10_000
        decoded.data.categories.size shouldBe 20
        decoded.data.tombstones.size shouldBe 200

        val mergeChMs = (t1 - t0) / 1_000_000.0
        val mergeLibMs = (t2 - t1) / 1_000_000.0
        val encodeMs = (t3 - t2) / 1_000_000.0
        val decodeMs = (t4 - t3) / 1_000_000.0
        println(
            "SYNC_PROFILE_JVM: books=2000 chapters=10000 categories=20 tombstones=200 " +
                "payloadBytes=${encoded.length} mergeChaptersMs=${"%.2f".format(mergeChMs)} " +
                "mergeLibraryMs=${"%.2f".format(mergeLibMs)} encodeMs=${"%.2f".format(encodeMs)} " +
                "decodeMs=${"%.2f".format(decodeMs)}",
        )
    }

    private class SimpleChapterRepository(initial: List<Chapter>) : ChapterRepository {
        val chapters: MutableMap<Long, Chapter> = initial.associateBy { it.id }.toMutableMap()

        override suspend fun update(chapterUpdate: ChapterUpdate) {
            val current = chapters[chapterUpdate.id] ?: return
            chapters[chapterUpdate.id] = current.copy(
                read = if (chapterUpdate.isSet(ChapterUpdate::read)) chapterUpdate.read!! else current.read,
                bookmark = if (chapterUpdate.isSet(ChapterUpdate::bookmark)) chapterUpdate.bookmark!! else current.bookmark,
                lastPageRead = if (chapterUpdate.isSet(ChapterUpdate::lastPageRead)) chapterUpdate.lastPageRead!! else current.lastPageRead,
            )
        }
        override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) = chapterUpdates.forEach { update(it) }
        override suspend fun updateFromRemote(
            removedIds: List<Long>,
            added: List<Chapter>,
            updated: List<ChapterRemoteUpdate>,
        ): List<Chapter> = emptyList()
        override suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> =
            chapters.values.filter { it.mangaId == mangaId }
        override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> = emptyList()
        override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> = emptyFlow()
        override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> = emptyList()
        override suspend fun getChapterById(id: Long): Chapter? = chapters[id]
        override suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyFilter: Boolean): Flow<List<Chapter>> = emptyFlow()
        override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? =
            chapters.values.firstOrNull { it.url == url && it.mangaId == mangaId }
        override suspend fun getChapterSummaryByMangaId(mangaId: Long): ChapterSummary =
            throw UnsupportedOperationException()
    }

    private class SimpleHistoryRepository(
        private val histories: List<History>,
        private val mangaIdByChapterId: Map<Long, Long>,
    ) : HistoryRepository {
        override fun getHistory(query: String): Flow<List<HistoryWithRelations>> = emptyFlow()
        override suspend fun getLastHistory(): HistoryWithRelations? = null
        override suspend fun getTotalReadDuration(): Long = 0L
        override suspend fun getHistoryByMangaId(mangaId: Long): List<History> =
            histories.filter { mangaIdByChapterId[it.chapterId] == mangaId }
        override suspend fun resetHistory(historyId: Long) = Unit
        override suspend fun resetHistoryByMangaId(mangaId: Long) = Unit
        override suspend fun deleteAllHistory(): Boolean = false
        override suspend fun deleteResetHistory() = Unit
        override suspend fun upsertHistory(historyUpdate: HistoryUpdate) = Unit
    }

    private companion object {
        const val TREE_A = "tree://disposable-a"
        const val TREE_B = "tree://disposable-b"
        const val FAV = 1_764_540_000_000L
        const val FAV_STALE = 1_760_000_000_000L
        const val T_OLD_ISO = "2026-11-01T00:00:00Z"
        const val NOW_MS = 1_765_000_000_000L
        // After T_OLD_ISO (2026-11-01): a reseed clock later than the tombstone,
        // so leaked reseed authority would supersede it and the test would notice.
        const val RESEED_MS = 1_793_577_600_000L
    }

    // endregion
}
