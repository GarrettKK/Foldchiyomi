package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.library.LayoutPreferenceStore
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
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
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository

/**
 * Verifies that [SyncManager.syncNow] uses batched repository queries instead of
 * N+1 per-manga queries across snapshot loading and library application, while
 * producing identical sync results.
 */
class SyncManagerBatchQueryTest {

    @Test
    fun `syncPass executes O(1) batch repository queries instead of N per-manga queries`() = runTest {
        val bookCount = 200
        val uninstalledSourceId = 999L
        val folderUri = "content://sync/folder"
        val nowMillis = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()

        val initialBooks = (1..bookCount).map { idx ->
            Manga.create().copy(
                id = idx.toLong(),
                source = uninstalledSourceId,
                url = "/book/$idx",
                title = "Book $idx",
                remoteTitle = "Book $idx",
                favoriteAt = 2_000L + idx,
            )
        }
        val initialChapters = initialBooks.map { book ->
            Chapter.create().copy(
                id = book.id * 10L,
                mangaId = book.id,
                url = "/ch/1",
                name = "Ch 1",
                read = book.id % 2L == 0L,
                lastPageRead = if (book.id % 2L == 0L) 10L else 0L,
            )
        }
        val initialHistories = initialChapters
            .filter { it.read }
            .map { chapter ->
                History(
                    id = chapter.id,
                    chapterId = chapter.id,
                    readAt = Date(nowMillis - 60_000L),
                    readDuration = 100L,
                )
            }

        val mangaRepo = CountingMangaRepository(initialBooks)
        val chapterRepo = CountingChapterRepository(initialChapters)
        val historyRepo = CountingHistoryRepository(initialHistories, initialChapters)
        val categoryRepo = CountingCategoryRepository(
            categories = listOf(Category(id = 1L, name = "Reading", order = 0L, flags = 0L)),
            mangaCategories = mangaRepo.mangaCategories,
        )
        val stubRepo = CountingStubSourceRepository()

        // Remote file has earlier favoriteAt on first 50 books (triggers immediate guarded favoriteAt updates),
        // assigns "Reading" category to first 10 books (leaving 189 unchanged to prove O(1) skip),
        // carries a non-blank uninstalled source name, and tombstones book #200.
        val remoteManga = initialBooks.take(bookCount - 1).mapIndexed { idx, book ->
            SyncLibraryEntry(
                sourceId = uninstalledSourceId,
                sourceName = "Remote Extension",
                sourceLang = "en",
                url = book.url,
                title = book.title,
                favoriteAt = if (idx < 50) 1_000L + idx else book.favoriteAt,
                categories = if (idx < 10) listOf("Reading") else emptyList(),
            )
        }
        val remoteTombstones = listOf(
            SyncTombstone(
                kind = SyncTombstone.Kind.MANGA,
                sourceId = uninstalledSourceId,
                url = initialBooks.last().url,
                deletedAt = Instant.ofEpochMilli(nowMillis - 1_000L).toString(),
            ),
        )
        val remoteCategories = listOf(
            SyncCategoryEntry(
                name = "Reading",
                order = 0L,
                flags = 0L,
                updatedAt = Instant.ofEpochMilli(nowMillis - 1_000L).toString(),
            ),
        )
        val store = InMemorySyncFileStore(
            content = SyncFileCodec.encode(
                SyncFileData(
                    manga = remoteManga,
                    categories = remoteCategories,
                    tombstones = remoteTombstones,
                ),
            ),
        )

        val manager = SyncManager(
            chapterRepository = chapterRepo,
            historyRepository = historyRepo,
            mangaRepository = mangaRepo,
            categoryRepository = categoryRepo,
            sourceManager = FakeSourceManager(),
            stubSourceRepository = stubRepo,
            publishedStore = InMemoryPublishedStore(
                SyncPublishedState(
                    mangaKeys = initialBooks.map { SyncMangaKey(it.source, it.url) }.toSet(),
                    folderUri = folderUri,
                ),
            ),
            fileStore = store,
            preferences = mockSyncPreferences(folderUri),
            appScope = CoroutineScope(SupervisorJob()),
            layoutPreferences = mockLayoutPreferences(),
        ).apply {
            this.nowMillis = { nowMillis }
        }

        manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // 1. getLibraryManga deduplicated: called once, not twice.
        mangaRepo.getLibraryMangaCalls shouldBe 1

        // 2. loadLocalSnapshot uses batched chapter & history queries (0 per-manga calls).
        chapterRepo.singleGetCalls shouldBe 0
        chapterRepo.batchGetCalls shouldBe 1
        historyRepo.singleGetCalls shouldBe 0
        historyRepo.batchGetCalls shouldBe 1

        // 3. applyLibrary uses 1 batch pre-fetch and only re-reads the 10 books whose categories change
        //    (0 per-book reads for the 189 unchanged books).
        categoryRepo.batchGetCalls shouldBe 1
        categoryRepo.singleGetCalls shouldBe 10

        // 4. applyLibrary batches tombstone removals via updateAll and applies the 50 favoriteAt
        //    updates immediately after their freshness check so concurrent removals survive.
        mangaRepo.batchUpdateCalls shouldBe 1
        mangaRepo.singleUpdateCalls shouldBe 50

        // 5. applyLibrary deduplicates stubSourceRepository lookups & upserts per unique sourceId.
        stubRepo.getCalls shouldBe 1
        stubRepo.upsertCalls shouldBe 1

        // 6. Verify correctness of applied state and published file.
        mangaRepo.getMangaById(initialBooks.last().id).favoriteAt shouldBe null
        mangaRepo.getMangaById(initialBooks.first().id).favoriteAt shouldBe 1_000L
        mangaRepo.mangaCategories[initialBooks.first().id] shouldBe listOf(1L)
        stubRepo.upserted.single().name shouldBe "Remote Extension"

        val published = SyncFileCodec.decode(checkNotNull(store.content)) as SyncFileCodec.ParseResult.Ok
        published.data.manga shouldHaveSize (bookCount - 1)
        published.data.chapters shouldHaveSize (bookCount / 2)
    }

    @Test
    fun `applyLibrary clears stale categories when a previously removed book is re-added uncategorized`() = runTest {
        val sourceId = 999L
        val folderUri = "content://sync/folder"
        val nowMillis = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
        val reAddedAt = nowMillis - 1_000L

        // Previously removed from the library (favoriteAt == null), but stale manga_category
        // rows remain in SQLite because removal only clears favoriteAt.
        val removedBook = Manga.create().copy(
            id = 42L,
            source = sourceId,
            url = "/book/readded",
            title = "Re-Added Book",
            remoteTitle = "Re-Added Book",
            favoriteAt = null,
        )
        val mangaRepo = CountingMangaRepository(listOf(removedBook)).apply {
            mangaCategories[removedBook.id] = listOf(1L)
        }
        val chapterRepo = CountingChapterRepository(emptyList())
        val historyRepo = CountingHistoryRepository(emptyList(), emptyList())
        val categoryRepo = CountingCategoryRepository(
            categories = listOf(Category(id = 1L, name = "Action", order = 0L, flags = 0L)),
            mangaCategories = mangaRepo.mangaCategories,
        )
        val stubRepo = CountingStubSourceRepository()

        val remoteEntry = SyncLibraryEntry(
            sourceId = sourceId,
            sourceName = "Remote Extension",
            sourceLang = "en",
            url = removedBook.url,
            title = removedBook.title,
            favoriteAt = reAddedAt,
            categories = emptyList(),
        )
        val store = InMemorySyncFileStore(
            content = SyncFileCodec.encode(
                SyncFileData(
                    manga = listOf(remoteEntry),
                    categories = listOf(
                        SyncCategoryEntry(
                            name = "Action",
                            order = 0L,
                            flags = 0L,
                            updatedAt = Instant.ofEpochMilli(reAddedAt).toString(),
                        ),
                    ),
                ),
            ),
        )

        val manager = SyncManager(
            chapterRepository = chapterRepo,
            historyRepository = historyRepo,
            mangaRepository = mangaRepo,
            categoryRepository = categoryRepo,
            sourceManager = FakeSourceManager(),
            stubSourceRepository = stubRepo,
            publishedStore = InMemoryPublishedStore(SyncPublishedState(folderUri = folderUri)),
            fileStore = store,
            preferences = mockSyncPreferences(folderUri),
            appScope = CoroutineScope(SupervisorJob()),
            layoutPreferences = mockLayoutPreferences(),
        ).apply {
            this.nowMillis = { nowMillis }
        }

        manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        categoryRepo.singleGetCalls shouldBe 1
        mangaRepo.setMangaCategoriesCalls shouldBe listOf(removedBook.id to emptyList())
        mangaRepo.mangaCategories[removedBook.id] shouldBe emptyList()
        mangaRepo.getMangaById(removedBook.id).favoriteAt shouldBe reAddedAt
    }

    @Test
    fun `applyLibrary skips category overwrite when user edits a book after the batch prefetch`() = runTest {
        val sourceId = 999L
        val folderUri = "content://sync/folder"
        val nowMillis = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
        val olderIso = Instant.ofEpochMilli(nowMillis - 10_000L).toString()
        val newerIso = Instant.ofEpochMilli(nowMillis - 1_000L).toString()

        val book1 = Manga.create().copy(id = 1L, source = sourceId, url = "/book/1", title = "B1", favoriteAt = 1_000L)
        val book2 = Manga.create().copy(id = 2L, source = sourceId, url = "/book/2", title = "B2", favoriteAt = 1_000L)
        val mangaRepo = CountingMangaRepository(listOf(book1, book2)).apply {
            mangaCategories[1L] = listOf(1L) // Action
            mangaCategories[2L] = listOf(1L) // Action
            // Simulate user editing book2 -> Custom (3L) while applyLibrary is processing book1.
            onSetMangaCategories = { mangaId ->
                if (mangaId == 1L) {
                    mangaCategories[2L] = listOf(3L)
                }
            }
        }
        val categoryRepo = CountingCategoryRepository(
            categories = listOf(
                Category(id = 1L, name = "Action", order = 0L, flags = 0L),
                Category(id = 2L, name = "Reading", order = 1L, flags = 0L),
                Category(id = 3L, name = "Custom", order = 2L, flags = 0L),
            ),
            mangaCategories = mangaRepo.mangaCategories,
        )
        val store = InMemorySyncFileStore(
            content = SyncFileCodec.encode(
                SyncFileData(
                    manga = listOf(
                        SyncLibraryEntry(
                            sourceId = sourceId,
                            url = "/book/1",
                            title = "B1",
                            favoriteAt = 1_000L,
                            categories = listOf("Reading"),
                            categoriesUpdatedAt = newerIso,
                        ),
                        SyncLibraryEntry(
                            sourceId = sourceId,
                            url = "/book/2",
                            title = "B2",
                            favoriteAt = 1_000L,
                            categories = listOf("Reading"),
                            categoriesUpdatedAt = newerIso,
                        ),
                    ),
                    categories = listOf(
                        SyncCategoryEntry("Action", 0L, 0L, olderIso),
                        SyncCategoryEntry("Reading", 1L, 0L, olderIso),
                        SyncCategoryEntry("Custom", 2L, 0L, olderIso),
                    ),
                ),
            ),
        )
        val manager = SyncManager(
            chapterRepository = CountingChapterRepository(emptyList()),
            historyRepository = CountingHistoryRepository(emptyList(), emptyList()),
            mangaRepository = mangaRepo,
            categoryRepository = categoryRepo,
            sourceManager = FakeSourceManager(),
            stubSourceRepository = CountingStubSourceRepository(),
            publishedStore = InMemoryPublishedStore(
                SyncPublishedState(
                    mangaKeys = setOf(SyncMangaKey(sourceId, "/book/1"), SyncMangaKey(sourceId, "/book/2")),
                    bookCategories = listOf(
                        PublishedBookCategories(sourceId, "/book/1", listOf("Action"), olderIso),
                        PublishedBookCategories(sourceId, "/book/2", listOf("Action"), olderIso),
                    ),
                    folderUri = folderUri,
                ),
            ),
            fileStore = store,
            preferences = mockSyncPreferences(folderUri),
            appScope = CoroutineScope(SupervisorJob()),
            layoutPreferences = mockLayoutPreferences(),
        ).apply {
            this.nowMillis = { nowMillis }
        }

        manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // Book 1 applied Reading; Book 2 kept concurrent user edit Custom (3L).
        mangaRepo.mangaCategories[1L] shouldBe listOf(2L)
        mangaRepo.mangaCategories[2L] shouldBe listOf(3L)
    }

    @Test
    fun `applyLibrary does not resurrect a book removed concurrently while later books apply`() = runTest {
        val sourceId = 999L
        val folderUri = "content://sync/folder"
        val nowMillis = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()

        val book1 = Manga.create().copy(id = 1L, source = sourceId, url = "/book/1", title = "B1", favoriteAt = 2_000L)
        val book2 = Manga.create().copy(id = 2L, source = sourceId, url = "/book/2", title = "B2", favoriteAt = 2_000L)
        val mangaRepo = CountingMangaRepository(listOf(book1, book2)).apply {
            // Simulate user removing book1 from library while applyLibrary is processing book2.
            onGetMangaById = { mangaId ->
                if (mangaId == 2L) {
                    removeFromLibraryDirect(1L)
                }
            }
        }
        val store = InMemorySyncFileStore(
            content = SyncFileCodec.encode(
                SyncFileData(
                    manga = listOf(
                        SyncLibraryEntry(sourceId = sourceId, url = "/book/1", title = "B1", favoriteAt = 1_000L),
                        SyncLibraryEntry(sourceId = sourceId, url = "/book/2", title = "B2", favoriteAt = 2_000L),
                    ),
                ),
            ),
        )
        val manager = SyncManager(
            chapterRepository = CountingChapterRepository(emptyList()),
            historyRepository = CountingHistoryRepository(emptyList(), emptyList()),
            mangaRepository = mangaRepo,
            categoryRepository = CountingCategoryRepository(emptyList(), mangaRepo.mangaCategories),
            sourceManager = FakeSourceManager(),
            stubSourceRepository = CountingStubSourceRepository(),
            publishedStore = InMemoryPublishedStore(
                SyncPublishedState(
                    mangaKeys = setOf(SyncMangaKey(sourceId, "/book/1"), SyncMangaKey(sourceId, "/book/2")),
                    folderUri = folderUri,
                ),
            ),
            fileStore = store,
            preferences = mockSyncPreferences(folderUri),
            appScope = CoroutineScope(SupervisorJob()),
            layoutPreferences = mockLayoutPreferences(),
        ).apply {
            this.nowMillis = { nowMillis }
        }

        manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // Book 1's concurrent removal must survive instead of being resurrected by a deferred updateAll.
        mangaRepo.getMangaById(1L).favoriteAt shouldBe null
    }

    private fun mockSyncPreferences(folderUri: String): SyncPreferences {
        val folderPref = mockk<Preference<String>> { every { get() } returns folderUri }
        val outcomePref = mockk<Preference<String>>(relaxed = true)
        val atPref = mockk<Preference<Long>>(relaxed = true)
        return mockk {
            every { syncFolderUri } returns folderPref
            every { lastSyncOutcome } returns outcomePref
            every { lastSyncAt } returns atPref
        }
    }

    private fun mockLayoutPreferences(): LayoutPreferenceStore = mockk {
        coEvery { exportLayout() } returns null
        every { acceptsPortable(any()) } returns false
    }

    private class InMemorySyncFileStore(var content: String? = null) : SyncFileStore {
        override suspend fun read(): SyncFileStore.ReadResult =
            content?.let { SyncFileStore.ReadResult.Content(it) } ?: SyncFileStore.ReadResult.NotFound

        override suspend fun write(text: String): Boolean {
            content = text
            return true
        }

        override suspend fun writeIfUnchanged(
            text: String,
            expected: SyncFileStore.ReadResult,
        ): SyncFileStore.WriteResult {
            this.content = text
            return SyncFileStore.WriteResult.Written
        }
    }

    private class CountingMangaRepository(initial: List<Manga>) : MangaRepository {
        private val byId = initial.associateBy { it.id }.toMutableMap()
        val mangaCategories = mutableMapOf<Long, List<Long>>()
        val setMangaCategoriesCalls = mutableListOf<Pair<Long, List<Long>>>()
        var getLibraryMangaCalls = 0
        var singleUpdateCalls = 0
        var batchUpdateCalls = 0
        var onGetMangaById: ((Long) -> Unit)? = null
        var onSetMangaCategories: ((Long) -> Unit)? = null

        fun removeFromLibraryDirect(id: Long) {
            val current = byId[id] ?: return
            byId[id] = current.copy(favoriteAt = null)
        }

        override suspend fun getMangaById(id: Long): Manga {
            onGetMangaById?.invoke(id)
            return byId.getValue(id)
        }
        override fun getMangaByIdAsFlow(id: Long): Flow<Manga> = emptyFlow()
        override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? =
            byId.values.firstOrNull { it.url == url && it.source == sourceId }
        override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> = emptyFlow()
        override suspend fun getFavorites(): List<Manga> = byId.values.filter { it.favoriteAt != null }
        override suspend fun getReadMangaNotInLibrary(): List<Manga> = emptyList()
        override suspend fun getLibraryManga(): List<LibraryManga> {
            getLibraryMangaCalls++
            return byId.values
                .filter { it.favoriteAt != null }
                .map { manga ->
                    LibraryManga(
                        manga = manga,
                        categories = mangaCategories[manga.id].orEmpty(),
                        totalChapters = 0L,
                        readCount = 0L,
                        bookmarkCount = 0L,
                        latestUpload = 0L,
                        chapterFetchedAt = 0L,
                        lastRead = 0L,
                    )
                }
        }
        override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> = emptyFlow()
        override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> = emptyFlow()
        override suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount> =
            emptyList()
        override suspend fun getUpcomingManga(
            statuses: Set<Long>,
            excludedCategories: List<Long>,
            includedCategories: List<Long>,
        ): Flow<List<Manga>> = emptyFlow()
        override suspend fun resetViewerFlags(): Boolean = false
        override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
            setMangaCategoriesCalls += mangaId to categoryIds
            mangaCategories[mangaId] = categoryIds
            onSetMangaCategories?.invoke(mangaId)
        }
        override suspend fun update(update: MangaUpdate): Boolean {
            singleUpdateCalls++
            applyUpdate(update)
            return true
        }
        override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
            batchUpdateCalls++
            mangaUpdates.forEach { applyUpdate(it) }
            return true
        }
        private fun applyUpdate(update: MangaUpdate) {
            val current = byId[update.id] ?: return
            byId[update.id] = current.copy(favoriteAt = update.favoriteAt)
        }
        override suspend fun updateRemote(update: MangaRemoteUpdate): Boolean = true
        override suspend fun updateUserMetadata(id: Long, edits: MangaUserEdits): Boolean = true
        override suspend fun insertNetworkManga(manga: List<Manga>): List<Manga> = manga.map { incoming ->
            val existing = byId.values.firstOrNull {
                it.source == incoming.source && it.url == incoming.url
            }
            if (existing != null) {
                val upserted = if (existing.favoriteAt == null) {
                    incoming.copy(id = existing.id)
                } else {
                    existing
                }
                byId[existing.id] = upserted
                upserted
            } else {
                val nextId = (byId.keys.maxOrNull() ?: 0L) + 1L
                val inserted = incoming.copy(id = if (incoming.id > 0L) incoming.id else nextId)
                byId[inserted.id] = inserted
                inserted
            }
        }
        override suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean) = Unit
        override suspend fun getExcludedScanlators(mangaId: Long): Set<String> = emptySet()
        override fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>> = emptyFlow()
        override suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>) = Unit
    }

    private class CountingChapterRepository(private val chapters: List<Chapter>) : ChapterRepository {
        var singleGetCalls = 0
        var batchGetCalls = 0

        override suspend fun update(chapterUpdate: ChapterUpdate) = Unit
        override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) = Unit
        override suspend fun updateFromRemote(
            removedIds: List<Long>,
            added: List<Chapter>,
            updated: List<ChapterRemoteUpdate>,
        ): List<Chapter> = emptyList()
        override suspend fun getChapterByMangaId(mangaId: Long, applyScanlatorFilter: Boolean): List<Chapter> {
            singleGetCalls++
            return chapters.filter { it.mangaId == mangaId }
        }
        override suspend fun getChaptersByMangaIds(mangaIds: List<Long>): List<Chapter> {
            batchGetCalls++
            val idSet = mangaIds.toSet()
            return chapters.filter { it.mangaId in idSet }
        }
        override suspend fun getChapterSummaryByMangaId(mangaId: Long): ChapterSummary = ChapterSummary(0, 0.0)
        override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> = emptyList()
        override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> = emptyFlow()
        override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> = emptyList()
        override suspend fun getChapterById(id: Long): Chapter? = chapters.firstOrNull { it.id == id }
        override suspend fun getChapterByMangaIdAsFlow(
            mangaId: Long,
            applyScanlatorFilter: Boolean,
        ): Flow<List<Chapter>> = emptyFlow()
        override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? = null
    }

    private class CountingHistoryRepository(
        private val histories: List<History>,
        chapters: List<Chapter>,
    ) : HistoryRepository {
        private val mangaIdByChapterId = chapters.associate { it.id to it.mangaId }
        var singleGetCalls = 0
        var batchGetCalls = 0

        override fun getHistory(query: String): Flow<List<HistoryWithRelations>> = emptyFlow()
        override suspend fun getLastHistory(): HistoryWithRelations? = null
        override suspend fun getTotalReadDuration(): Long = 0L
        override suspend fun getHistoryByMangaId(mangaId: Long): List<History> {
            singleGetCalls++
            return histories.filter { mangaIdByChapterId[it.chapterId] == mangaId }
        }
        override suspend fun getHistoryByMangaIds(mangaIds: List<Long>): List<History> {
            batchGetCalls++
            val idSet = mangaIds.toSet()
            return histories.filter { mangaIdByChapterId[it.chapterId] in idSet }
        }
        override suspend fun resetHistory(historyId: Long) = Unit
        override suspend fun resetHistoryByMangaId(mangaId: Long) = Unit
        override suspend fun deleteAllHistory(): Boolean = true
        override suspend fun deleteResetHistory() = Unit
        override suspend fun upsertHistory(historyUpdate: HistoryUpdate) = Unit
    }

    private class CountingCategoryRepository(
        private val categories: List<Category>,
        private val mangaCategories: MutableMap<Long, List<Long>>,
    ) : CategoryRepository {
        var singleGetCalls = 0
        var batchGetCalls = 0

        override suspend fun get(id: Long): Category? = categories.firstOrNull { it.id == id }
        override suspend fun getAll(): List<Category> = categories
        override fun getAllAsFlow(): Flow<List<Category>> = emptyFlow()
        override suspend fun getCategoriesByMangaId(mangaId: Long): List<Category> {
            singleGetCalls++
            val ids = mangaCategories[mangaId].orEmpty().toSet()
            return categories.filter { it.id in ids }
        }
        override suspend fun getCategoryIdsByMangaIds(mangaIds: List<Long>): Map<Long, List<Long>> {
            batchGetCalls++
            return mangaIds.distinct()
                .mapNotNull { id -> mangaCategories[id]?.let { id to it } }
                .toMap()
        }
        override fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>> = emptyFlow()
        override suspend fun insert(category: NewCategory) = Unit
        override suspend fun insertAll(categories: List<NewCategory>) = Unit
        override suspend fun updateName(categoryId: Long, name: String) = Unit
        override suspend fun updateFlags(categoryId: Long, flags: Long) = Unit
        override suspend fun updateAllFlags(flags: Long) = Unit
        override suspend fun updateAllOrders(orderedIds: List<Long>) = Unit
        override suspend fun delete(categoryId: Long) = Unit
    }

    private class CountingStubSourceRepository : StubSourceRepository {
        val upserted = mutableListOf<StubSource>()
        var getCalls = 0
        var upsertCalls = 0

        override fun subscribeAll(): Flow<List<StubSource>> = emptyFlow()
        override suspend fun getStubSource(id: Long): StubSource? {
            getCalls++
            return upserted.lastOrNull { it.id == id }
        }
        override suspend fun upsertStubSource(id: Long, lang: String, name: String) {
            upsertCalls++
            upserted += StubSource(id = id, lang = lang, name = name)
        }
    }
}
