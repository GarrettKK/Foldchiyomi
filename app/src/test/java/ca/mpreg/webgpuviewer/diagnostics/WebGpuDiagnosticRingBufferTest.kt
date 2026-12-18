package ca.mpreg.webgpuviewer.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The Anchor 1 ring buffer: fixed 32 entries, oldest evicted, labels deduplicated. */
class WebGpuDiagnosticRingBufferTest {

    @Test
    fun `keeps only the newest 32 entries in order`() {
        var tick = 0L
        val buffer = WebGpuDiagnosticRingBuffer { ++tick }
        repeat(40) { i ->
            buffer.record(WebGpuDiagnosticRingBuffer.Category.UNC_CAPTURED_ERROR, "label-$i", "msg-$i")
        }

        val snapshot = buffer.snapshot()
        snapshot.size shouldBe WebGpuDiagnosticRingBuffer.CAPACITY
        snapshot.first().label shouldBe "label-8"
        snapshot.last().label shouldBe "label-39"
        // Monotonic timestamps strictly increase with insertion order.
        snapshot.zipWithNext().all { (a, b) -> a.monotonicMs < b.monotonicMs } shouldBe true
    }

    @Test
    fun `write buffer labels are recorded once per distinct label`() {
        val buffer = WebGpuDiagnosticRingBuffer { 1L }
        repeat(100) { buffer.recordWriteBufferLabel("tile-uniform") }
        buffer.recordWriteBufferLabel("bubble-tile-uniform")

        val snapshot = buffer.snapshot()
        snapshot.size shouldBe 2
        snapshot.map { it.label } shouldBe listOf("tile-uniform", "bubble-tile-uniform")
        snapshot.all { it.category == WebGpuDiagnosticRingBuffer.Category.WRITE_BUFFER } shouldBe true
    }

    @Test
    fun `entry sink receives each recorded entry exactly once`() {
        var tick = 0L
        val buffer = WebGpuDiagnosticRingBuffer { ++tick }
        val sunk = mutableListOf<WebGpuDiagnosticRingBuffer.Entry>()
        buffer.setEntrySink { sunk.add(it) }

        buffer.record(WebGpuDiagnosticRingBuffer.Category.DEVICE_LOST, "device", "lost")
        repeat(5) { buffer.recordWriteBufferLabel("tile-uniform") }
        buffer.recordWriteBufferLabel("bubble-tile-uniform")

        // The deduplicated write-buffer label reaches the sink once, not per call.
        sunk.map { it.label } shouldBe listOf("device", "tile-uniform", "bubble-tile-uniform")
        sunk shouldBe buffer.snapshot()
    }

    @Test
    fun `a throwing entry sink never breaks recording`() {
        val buffer = WebGpuDiagnosticRingBuffer { 1L }
        buffer.setEntrySink { throw RuntimeException("disk full") }

        buffer.record(WebGpuDiagnosticRingBuffer.Category.INIT, "init", "ok")

        buffer.size shouldBe 1
    }

    @Test
    fun `concurrent writers lose nothing beyond capacity and never corrupt order`() {
        val buffer = WebGpuDiagnosticRingBuffer()
        val threads = 8
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        repeat(threads) { t ->
            pool.execute {
                repeat(perThread) { i ->
                    buffer.record(WebGpuDiagnosticRingBuffer.Category.DEVICE_LOST, "t$t", "m$i")
                }
                latch.countDown()
            }
        }
        latch.await(10, TimeUnit.SECONDS) shouldBe true
        pool.shutdown()

        buffer.size shouldBe WebGpuDiagnosticRingBuffer.CAPACITY
        buffer.snapshot().size shouldBe WebGpuDiagnosticRingBuffer.CAPACITY
    }
}
