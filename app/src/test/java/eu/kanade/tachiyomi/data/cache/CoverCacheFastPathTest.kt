package eu.kanade.tachiyomi.data.cache

import android.content.Context
import eu.kanade.tachiyomi.util.storage.DiskUtil
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.manga.model.Manga
import java.io.ByteArrayInputStream
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CoverCacheFastPathTest {

    @TempDir
    lateinit var tempDir: File

    private fun fakeContext(): Context = mockk {
        every { getExternalFilesDir(any()) } returns null
        every { filesDir } returns tempDir
    }

    @Test
    fun `empty fast path, setCustomCoverToCache, deleteCustomCover, and pre-existing disk index stay accurate`() = runTest {
        val emptyCache = CoverCache(backgroundScope, fakeContext())
        advanceUntilIdle()

        // No custom covers exist -> empty fast path returns false without allocating Files
        emptyCache.hasCustomCover(1L) shouldBe false
        emptyCache.hasCustomCover(999L) shouldBe false

        // Adding a custom cover updates lookup cache and flips fast path on
        val manga42 = Manga.create().copy(id = 42L)
        emptyCache.setCustomCoverToCache(manga42, ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)))
        emptyCache.hasCustomCover(42L) shouldBe true
        emptyCache.hasCustomCover(43L) shouldBe false

        // Deleting removes it and re-enables empty fast path
        emptyCache.deleteCustomCover(42L) shouldBe true
        emptyCache.hasCustomCover(42L) shouldBe false

        // Pre-existing file discovered during background init is indexed properly
        val customDir = File(tempDir, "covers/custom").apply { mkdirs() }
        File(customDir, DiskUtil.hashKeyForDisk("77")).writeBytes(byteArrayOf(5, 6, 7, 8))
        val preloadedCache = CoverCache(backgroundScope, fakeContext())
        advanceUntilIdle()

        preloadedCache.hasCustomCover(77L) shouldBe true
        preloadedCache.hasCustomCover(78L) shouldBe false

        // JVM CPU microbenchmark (Linux CI JVM only — NOT Android device performance)
        val iterations = 20_000
        val emptyStartNs = System.nanoTime()
        var accEmpty = false
        for (i in 0 until iterations) {
            accEmpty = accEmpty xor emptyCache.hasCustomCover((i % 200).toLong())
        }
        val emptyMs = (System.nanoTime() - emptyStartNs) / 1_000_000.0

        val warmStartNs = System.nanoTime()
        var accWarm = false
        for (i in 0 until iterations) {
            accWarm = accWarm xor preloadedCache.hasCustomCover((i % 200).toLong())
        }
        val warmMs = (System.nanoTime() - warmStartNs) / 1_000_000.0

        val legacyStartNs = System.nanoTime()
        var accLegacy = false
        for (i in 0 until iterations) {
            accLegacy = accLegacy xor (preloadedCache.getCustomCoverFile((i % 200).toLong()).name.isEmpty())
        }
        val legacyMs = (System.nanoTime() - legacyStartNs) / 1_000_000.0

        println(
            "COVER_CACHE_BENCH (JVM x86_64 20k lookups): " +
                "legacy_md5_file=${"%.2f".format(legacyMs)}ms | " +
                "fast_empty=${"%.2f".format(emptyMs)}ms | " +
                "fast_cached=${"%.2f".format(warmMs)}ms (guards=$accEmpty/$accWarm/$accLegacy)",
        )
    }
}
