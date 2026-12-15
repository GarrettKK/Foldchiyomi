package tachiyomi.data.manga

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga

class RepositoryChunkingTest {

    @Test
    fun `getMangasByIds handles more than 999 ids via chunked SQLite queries`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val db = DatabaseBindings.providesDatabase(driver)
            val libraryPreferences = mockk<LibraryPreferences> {
                every { defaultChapterFlags() } returns 0L
            }
            val mangaRepo = MangaRepositoryImpl(db, libraryPreferences)

            val total = 1_250
            val inserted = mangaRepo.insertNetworkManga(
                (1..total).map { idx ->
                    Manga.create().copy(
                        source = 5L,
                        url = "/manga/$idx",
                        title = "Title $idx",
                        remoteTitle = "Title $idx",
                        favoriteAt = 1_700_000_000_000L + idx,
                    )
                },
            )
            inserted shouldHaveSize total

            val fetched = mangaRepo.getMangasByIds(inserted.map { it.id })
            fetched shouldHaveSize total
            fetched.map { it.id }.toSet() shouldBe inserted.map { it.id }.toSet()
        } finally {
            driver.close()
        }
    }

    @Test
    fun `getMangasByIds returns each manga once when a duplicate id falls in a later chunk`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val db = DatabaseBindings.providesDatabase(driver)
            val libraryPreferences = mockk<LibraryPreferences> {
                every { defaultChapterFlags() } returns 0L
            }
            val mangaRepo = MangaRepositoryImpl(db, libraryPreferences)

            val total = 1_250
            val inserted = mangaRepo.insertNetworkManga(
                (1..total).map { idx ->
                    Manga.create().copy(
                        source = 5L,
                        url = "/manga/$idx",
                        title = "Title $idx",
                        remoteTitle = "Title $idx",
                        favoriteAt = 1_700_000_000_000L + idx,
                    )
                },
            )
            // First id repeated at the end: without dedupe it lands in a
            // later chunk and its row comes back twice.
            val fetched = mangaRepo.getMangasByIds(inserted.map { it.id } + inserted.first().id)
            fetched shouldHaveSize total
            fetched.map { it.id }.toSet() shouldBe inserted.map { it.id }.toSet()
        } finally {
            driver.close()
        }
    }

    @Test
    fun `chapter updateFromRemote removes more than 999 chapters via chunked SQLite queries`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val db = DatabaseBindings.providesDatabase(driver)
            val libraryPreferences = mockk<LibraryPreferences> {
                every { defaultChapterFlags() } returns 0L
            }
            val mangaRepo = MangaRepositoryImpl(db, libraryPreferences)
            val chapterRepo = ChapterRepositoryImpl(db)

            val manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = 5L,
                        url = "/manga/big",
                        title = "Big Series",
                        remoteTitle = "Big Series",
                        favoriteAt = 1_700_000_000_000L,
                    ),
                ),
            ).single()

            val totalChapters = 1_250
            val added = chapterRepo.updateFromRemote(
                removedIds = emptyList(),
                added = (1..totalChapters).map { idx ->
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = "/ch/$idx",
                        name = "Chapter $idx",
                        chapterNumber = idx.toDouble(),
                        sourceOrder = idx.toLong(),
                    )
                },
                updated = emptyList(),
            )
            added shouldHaveSize totalChapters

            chapterRepo.updateFromRemote(
                removedIds = added.map { it.id },
                added = emptyList(),
                updated = emptyList(),
            )
            chapterRepo.getChapterByMangaId(manga.id) shouldBe emptyList()
        } finally {
            driver.close()
        }
    }
}
