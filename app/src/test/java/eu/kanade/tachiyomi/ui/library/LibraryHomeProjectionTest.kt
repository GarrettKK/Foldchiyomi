package eu.kanade.tachiyomi.ui.library

import eu.kanade.presentation.library.components.HomeChip
import eu.kanade.presentation.library.components.ShelfResumeInfo
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryHomeProjectionTest {

    @Test
    fun `computeHomeProjection matches chip filters, counts, hidden rail rules, and resume labels across 1000 items`() {
        val mangaSource = 10L
        val comicSource = 20L
        val items = (1L..1000L).associateWith { id ->
            val source = if (id % 5L == 0L) comicSource else mangaSource
            val readCount = if (id % 4L == 0L) 3L else 0L
            LibraryItem(
                libraryManga = LibraryManga(
                    manga = Manga.create().copy(id = id, source = source, title = "Book $id"),
                    categories = listOf(1L),
                    totalChapters = 10L,
                    readCount = readCount,
                    bookmarkCount = 0L,
                    latestUpload = 0L,
                    chapterFetchedAt = 0L,
                    lastRead = 0L,
                ),
                downloadCount = 0,
                unreadCount = 10L - readCount,
                isLocal = false,
                sourceName = "Test",
                sourceLanguage = "en",
                badges = LibraryItem.Badges(
                    downloadCount = 0,
                    unreadCount = 10L - readCount,
                    isLocal = false,
                    sourceLanguage = "en",
                    isHot = id <= 50L,
                    isUpdateSoon = id in 51L..120L,
                ),
            )
        }
        val homeIds = (1L..990L).toList() // 991..1000 excluded (hidden categories)
        val magazineIds = setOf(2L, 5L)
        val continueHistory = listOf(
            HistoryWithRelations(
                id = 101L,
                chapterId = 1001L,
                mangaId = 4L,
                title = "Book 4",
                chapterNumber = 3.0,
                readAt = Date(2000L),
                readDuration = 100L,
                coverData = MangaCover(4L, mangaSource, true, null, 0L),
                lastPageRead = 5L,
            ),
            HistoryWithRelations(
                id = 102L,
                chapterId = 1002L,
                mangaId = 995L, // Hidden when showHiddenCategories == false
                title = "Book 995",
                chapterNumber = 1.0,
                readAt = Date(1000L),
                readDuration = 50L,
                coverData = MangaCover(995L, comicSource, true, null, 0L),
                lastPageRead = 2L,
            ),
        )

        val startNs = System.nanoTime()
        val allProjection = LibraryViewModel.computeHomeProjection(
            favoritesById = items,
            homeIds = homeIds,
            showHiddenCategories = false,
            chip = HomeChip.All,
            magazineIds = magazineIds,
            comicsSourceIds = setOf(comicSource),
            mangaSourceIds = setOf(mangaSource),
            continueReading = continueHistory,
        )
        val projMs = (System.nanoTime() - startNs) / 1_000_000.0

        allProjection.orderedHomeItems.size shouldBe 990
        allProjection.magazineItems.map { it.id } shouldContainExactly listOf(2L, 5L)
        allProjection.homeItems.size shouldBe 988
        allProjection.homeChipCounts[HomeChip.All] shouldBe 988
        allProjection.homeChipCounts[HomeChip.Magazines] shouldBe 2
        allProjection.homeChipCounts[HomeChip.Hot] shouldBe 50
        allProjection.homeChipCounts[HomeChip.UpdateSoon] shouldBe 70
        allProjection.homeChipCounts[HomeChip.Comics] shouldBe 197
        allProjection.homeChipCounts[HomeChip.Manga] shouldBe 791

        // Hidden rail filter excludes 995 unless showHiddenCategories = true
        allProjection.continueReading.map { it.mangaId } shouldContainExactly listOf(4L)
        allProjection.continueReadingProgress[4L] shouldBe 30
        allProjection.shelfResumeInfo[4L] shouldBe ShelfResumeInfo("Ch. 3", isNextUp = false)
        allProjection.shelfResumeInfo[8L] shouldBe ShelfResumeInfo("7 unread", isNextUp = true)

        val shownHidden = LibraryViewModel.computeHomeProjection(
            favoritesById = items,
            homeIds = homeIds,
            showHiddenCategories = true,
            chip = HomeChip.Magazines,
            magazineIds = magazineIds,
            comicsSourceIds = setOf(comicSource),
            mangaSourceIds = setOf(mangaSource),
            continueReading = continueHistory,
        )
        shownHidden.homeItems.map { it.id } shouldContainExactly listOf(2L, 5L)
        shownHidden.continueReading.map { it.mangaId } shouldContainExactly listOf(4L, 995L)

        println("LIBRARY_PROJECTION_BENCH (JVM x86_64 1k titles): ${"%.2f".format(projMs)}ms")
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `separating ephemeral UI state avoids recomputing heavy projection on shelf swipes and selection`() = runTest {
        var projectionRecomputations = 0
        val upstreamLibrary = MutableStateFlow(1)
        val activeShelfIndex = MutableStateFlow(0)
        val projectionFlow = upstreamLibrary.map { version ->
            projectionRecomputations += 1
            "projection-$version"
        }.stateIn(backgroundScope, SharingStarted.Eagerly, "init")
        testScheduler.runCurrent()

        val combined = combine(projectionFlow, activeShelfIndex) { proj, shelf -> proj to shelf }
        val observed = mutableListOf<Pair<String, Int>>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            combined.collect { observed.add(it) }
        }
        repeat(25) { step ->
            activeShelfIndex.value = step + 1
        }
        testScheduler.runCurrent()
        collector.cancel()
        observed.last() shouldBe ("projection-1" to 25)
        projectionRecomputations shouldBe 1
    }
}
