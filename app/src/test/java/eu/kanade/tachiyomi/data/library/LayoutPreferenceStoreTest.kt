package eu.kanade.tachiyomi.data.library

import android.content.Context
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import java.io.File

class LayoutPreferenceStoreTest {

    @TempDir
    lateinit var files: File

    @Test
    fun `first edit keeps the exact legacy file and corruption recovers the rolling backup`() = runTest {
        val primary = File(files, "layout_prefs_v1.json")
        val legacy = """ {
            "version": 1,
            "categories": {},
            "profiles": {"TabletPortrait": {"columns": 4}},
            "future": {"keep": true}
        }
        """
        primary.writeText(legacy)
        val store = createStore(backgroundScope)
        store.setColumns(LibraryPosture.TabletLandscape, isLandscape = true, columns = 6, home = false)
        store.setColumns(LibraryPosture.TabletLandscape, isLandscape = true, columns = 7, home = false)
        File(files, "layout_prefs.pre_migration.bak.json").readText() shouldBe legacy

        val restarted = createStore(backgroundScope)
        val saved = restarted.exportLayout()
        restarted.display(saved, LibraryPosture.TabletPortrait, false).columns shouldBe 4
        restarted.display(saved, LibraryPosture.TabletLandscape, true).columns shouldBe 7

        primary.writeText("[]")
        val recovered = createStore(backgroundScope)
        val backup = recovered.exportLayout()
        recovered.problem.value shouldBe LayoutPreferenceStore.Problem.Recovered
        recovered.display(backup, LibraryPosture.TabletLandscape, true).columns shouldBe 6
        recovered.display(backup, LibraryPosture.TabletPortrait, false).columns shouldBe 4
        backup?.get("future").toString() shouldBe """{"keep":true}"""
    }

    @Test
    fun `saved posture wins over legacy columns and unset preferences use posture defaults`() = runTest {
        File(files, "layout_prefs_v1.json").writeText("""{"version":1,"categories":{},"profiles":{}}""")
        val store = createStore(backgroundScope)
        store.display(null, LibraryPosture.TabletPortrait, false).homeColumns shouldBe 3
        store.display(null, LibraryPosture.InnerSquare, true).homeColumns shouldBe 3
        store.setColumns(LibraryPosture.TabletPortrait, isLandscape = false, columns = 5, home = true)
        store.display(store.exportLayout(), LibraryPosture.TabletPortrait, false).homeColumns shouldBe 5
    }

    private fun createStore(scope: CoroutineScope): LayoutPreferenceStore = LayoutPreferenceStore(
        context = mockk<Context> { every { filesDir } returns files },
        scope = scope,
        preferences = mockk<LibraryPreferences> {
            every { displayMode.get() } returns LibraryDisplayMode.CompactGrid
            every { landscapeColumns.get() } returns 5
            every { portraitColumns.get() } returns 3
            every { homeLandscapeColumns.isSet() } returns false
            every { homePortraitColumns.isSet() } returns true
            every { homeLandscapeColumns.get() } returns 4
            every { homePortraitColumns.get() } returns 3
        },
        getCategories = mockk<GetCategories> { coEvery { await() } returns emptyList() },
        trackerManager = mockk(),
    )
}
