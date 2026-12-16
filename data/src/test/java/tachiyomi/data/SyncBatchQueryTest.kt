package tachiyomi.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import java.util.Date
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga

class SyncBatchQueryTest {

    @Test
    fun `empty mangaIds list returns empty results without SQL errors`(): Unit = runBlocking {
        withInMemoryDb { db ->
            val chapterRepo = ChapterRepositoryImpl(db)
            val historyRepo = HistoryRepositoryImpl(db)
            val categoryRepo = CategoryRepositoryImpl(db)

            chapterRepo.getChaptersByMangaIds(emptyList()) shouldBe emptyList()
            historyRepo.getHistoryByMangaIds(emptyList()) shouldBe emptyList()
            categoryRepo.getCategoryIdsByMangaIds(emptyList()).shouldBeEmpty()
        }
    }

    @Test
    fun `batch queries handle more than 1000 mangaIds via chunked SQLite queries and deduplicate`(): Unit = runBlocking {
        withInMemoryDb { db ->
            val libraryPreferences = mockk<LibraryPreferences> {
                every { defaultChapterFlags() } returns 0L
            }
            val mangaRepo = MangaRepositoryImpl(db, libraryPreferences)
            val chapterRepo = ChapterRepositoryImpl(db)
            val historyRepo = HistoryRepositoryImpl(db)
            val categoryRepo = CategoryRepositoryImpl(db)

            categoryRepo.insertAll(
                listOf(
                    NewCategory(name = "Action", flags = 0L),
                    NewCategory(name = "Sci-Fi", flags = 0L),
                ),
            )
            val categories = categoryRepo.getAll().sortedBy { it.name }
            val actionId = categories[0].id
            val scifiId = categories[1].id

            val totalManga = 1_200
            val insertedManga = mangaRepo.insertNetworkManga(
                (1..totalManga).map { idx ->
                    Manga.create().copy(
                        source = 7L,
                        url = "/series/$idx",
                        title = "Series $idx",
                        remoteTitle = "Series $idx",
                        favoriteAt = 1_700_000_000_000L + idx,
                    )
                },
            )
            insertedManga shouldHaveSize totalManga

            // Insert 1 chapter per manga across all 1,200 manga.
            val addedChapters = chapterRepo.updateFromRemote(
                removedIds = emptyList(),
                added = insertedManga.mapIndexed { idx, manga ->
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = "/ch/${idx + 1}",
                        name = "Chapter 1",
                        chapterNumber = 1.0,
                        sourceOrder = 0L,
                        read = idx % 2 == 0,
                    )
                },
                updated = emptyList(),
            )
            addedChapters shouldHaveSize totalManga

            // Record history for every even-indexed manga (600 history rows) and
            // assign categories for every 3rd manga (400 manga; others remain uncategorized).
            val expectedHistoryChapterIds = mutableSetOf<Long>()
            val expectedCategoriesByMangaId = mutableMapOf<Long, Set<Long>>()
            db.transaction {
                insertedManga.forEachIndexed { idx, manga ->
                    if (idx % 2 == 0) {
                        val chapter = addedChapters[idx]
                        expectedHistoryChapterIds += chapter.id
                        db.historyQueries.upsert(
                            chapterId = chapter.id,
                            readAt = Date(1_700_000_100_000L + idx),
                            readDuration = 1_000L,
                        )
                    }
                    if (idx % 3 == 0) {
                        val catIds = if (idx % 6 == 0) listOf(actionId, scifiId) else listOf(actionId)
                        catIds.forEach { catId ->
                            db.manga_categoryQueries.insert(mangaId = manga.id, categoryId = catId)
                        }
                        expectedCategoriesByMangaId[manga.id] = catIds.toSet()
                    }
                }
            }

            // Include duplicate IDs spanning chunk boundaries to verify deduplication.
            val queryIds = insertedManga.map { it.id } + insertedManga.take(5).map { it.id }

            val chapters = chapterRepo.getChaptersByMangaIds(queryIds)
            chapters shouldHaveSize totalManga
            chapters.map { it.id }.toSet() shouldBe addedChapters.map { it.id }.toSet()

            val histories = historyRepo.getHistoryByMangaIds(queryIds)
            histories shouldHaveSize expectedHistoryChapterIds.size
            histories.map { it.chapterId }.toSet() shouldBe expectedHistoryChapterIds

            val categoryMap = categoryRepo.getCategoryIdsByMangaIds(queryIds)
            categoryMap.size shouldBe expectedCategoriesByMangaId.size
            categoryMap.forEach { (mangaId, catIds) ->
                catIds.toSet() shouldBe expectedCategoriesByMangaId[mangaId]
            }
            // Uncategorized manga must NOT carry a coalesced 0L sentinel (unlike libraryView).
            val uncategorizedId = insertedManga[1].id
            categoryMap[uncategorizedId] shouldBe null
        }
    }

    @Test
    fun `history upsert via HistoryRepositoryImpl is returned by getHistoryByMangaIds`(): Unit = runBlocking {
        withInMemoryDb { db ->
            val libraryPreferences = mockk<LibraryPreferences> {
                every { defaultChapterFlags() } returns 0L
            }
            val mangaRepo = MangaRepositoryImpl(db, libraryPreferences)
            val chapterRepo = ChapterRepositoryImpl(db)
            val historyRepo = HistoryRepositoryImpl(db)

            val manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = 1L,
                        url = "/solo",
                        title = "Solo",
                        remoteTitle = "Solo",
                        favoriteAt = 1_700_000_000_000L,
                    ),
                ),
            ).single()
            val chapter = chapterRepo.updateFromRemote(
                removedIds = emptyList(),
                added = listOf(
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = "/ch/1",
                        name = "Ch 1",
                        chapterNumber = 1.0,
                    ),
                ),
                updated = emptyList(),
            ).single()

            val readAt = Date(1_700_000_500_000L)
            historyRepo.upsertHistory(HistoryUpdate(chapter.id, readAt, 42L))

            val fetched = historyRepo.getHistoryByMangaIds(listOf(manga.id))
            fetched shouldHaveSize 1
            fetched.single().chapterId shouldBe chapter.id
            fetched.single().readAt shouldBe readAt
        }
    }

    private suspend fun withInMemoryDb(block: suspend (Database) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val db = DatabaseBindings.providesDatabase(driver)
            block(db)
        } finally {
            driver.close()
        }
    }
}
