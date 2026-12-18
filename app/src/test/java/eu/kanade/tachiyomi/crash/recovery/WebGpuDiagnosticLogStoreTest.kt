package eu.kanade.tachiyomi.crash.recovery

import ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Breadcrumb persistence (crash report #9): entries written by one process
 * must be readable by the next one, the file stays capped, and corrupt
 * lines never take the whole log down.
 */
class WebGpuDiagnosticLogStoreTest {

    private fun entry(
        ms: Long,
        label: String,
        category: WebGpuDiagnosticRingBuffer.Category = WebGpuDiagnosticRingBuffer.Category.DEVICE_LOST,
    ) = WebGpuDiagnosticRingBuffer.Entry(
        monotonicMs = ms,
        category = category,
        label = label,
        message = "message for $label",
    )

    @Test
    fun `entries written by one instance are read back by a fresh instance`(@TempDir dir: File) {
        val file = File(dir, WebGpuDiagnosticLogStore.FILE_NAME)
        val writer = WebGpuDiagnosticLogStore(file)
        writer.append(entry(10L, "init", WebGpuDiagnosticRingBuffer.Category.INIT))
        writer.append(entry(20L, "device-lost"))

        // A fresh instance over the same file simulates the next process
        // reading the dead process's breadcrumbs at crash-export time.
        val readBack = WebGpuDiagnosticLogStore(file).readEntries()

        readBack shouldBe listOf(
            entry(10L, "init", WebGpuDiagnosticRingBuffer.Category.INIT),
            entry(20L, "device-lost"),
        )
    }

    @Test
    fun `the log is capped at the newest entries`(@TempDir dir: File) {
        val file = File(dir, WebGpuDiagnosticLogStore.FILE_NAME)
        val store = WebGpuDiagnosticLogStore(file, maxEntries = 4)
        repeat(6) { i -> store.append(entry(i.toLong(), "label-$i")) }

        val entries = WebGpuDiagnosticLogStore(file, maxEntries = 4).readEntries()
        entries.map { it.label } shouldBe listOf("label-2", "label-3", "label-4", "label-5")
    }

    @Test
    fun `trimming rewrites atomically and leaves no temp files behind`(@TempDir dir: File) {
        val file = File(dir, WebGpuDiagnosticLogStore.FILE_NAME)
        val store = WebGpuDiagnosticLogStore(file, maxEntries = 3)
        repeat(6) { i -> store.append(entry(i.toLong(), "label-$i")) }

        store.readEntries().map { it.label } shouldBe listOf("label-3", "label-4", "label-5")
        // The temp+rename trim never leaves a torn log or stray temp file.
        dir.listFiles().orEmpty().map { it.name } shouldBe listOf(WebGpuDiagnosticLogStore.FILE_NAME)
    }

    @Test
    fun `out-of-order appends read back in recording order`(@TempDir dir: File) {
        // Concurrent sink deliveries can land adjacent lines swapped; the
        // monotonic timestamps restore the true recording order on read.
        val file = File(dir, WebGpuDiagnosticLogStore.FILE_NAME)
        val store = WebGpuDiagnosticLogStore(file)
        store.append(entry(20L, "second-recorded"))
        store.append(entry(10L, "first-recorded"))

        store.readEntries().map { it.label } shouldBe listOf("first-recorded", "second-recorded")
    }

    @Test
    fun `corrupt lines are skipped and a missing file reads empty`(@TempDir dir: File) {
        val file = File(dir, WebGpuDiagnosticLogStore.FILE_NAME)
        WebGpuDiagnosticLogStore(file).readEntries() shouldBe emptyList()

        file.writeText("not json at all\n{\"monotonicMs\": 7, \"category\": \"INIT\", \"label\": \"ok\", \"message\": \"fine\"}\n")
        val entries = WebGpuDiagnosticLogStore(file).readEntries()

        entries.size shouldBe 1
        entries.single().label shouldBe "ok"
    }

    @Test
    fun `ring buffer sink persists breadcrumbs end to end`(@TempDir dir: File) {
        val file = File(dir, WebGpuDiagnosticLogStore.FILE_NAME)
        val store = WebGpuDiagnosticLogStore(file)
        var tick = 0L
        val buffer = WebGpuDiagnosticRingBuffer { ++tick }
        buffer.setEntrySink { store.append(it) }

        buffer.record(WebGpuDiagnosticRingBuffer.Category.UNC_CAPTURED_ERROR, "shader", "compile failed")
        buffer.recordWriteBufferLabel("tile-uniform")

        val persisted = WebGpuDiagnosticLogStore(file).readEntries()
        persisted shouldBe buffer.snapshot()
        persisted.map { it.label } shouldBe listOf("shader", "tile-uniform")
    }
}
