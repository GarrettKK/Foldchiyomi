package ca.mpreg.webgpuviewer.diagnostics

/**
 * Fixed-size, thread-safe ring buffer for WebGPU/Dawn diagnostics
 * (Extension Track, Priority Anchor 1).
 *
 * The Dawn callbacks (uncaptured errors, device-lost) can fire on driver
 * threads while the render thread is writing buffer labels, so every
 * operation is guarded by one lock and [snapshot] returns a copy. Only the
 * newest [CAPACITY] entries are kept: in a crash the tail is what matters,
 * and a bounded buffer can never grow into a memory problem of its own.
 *
 * Timestamps are monotonic milliseconds from an injectable clock (defaults
 * to `System.nanoTime`), so ordering survives wall-clock changes and tests
 * can drive time deterministically.
 */
class WebGpuDiagnosticRingBuffer(
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    enum class Category {
        UNC_CAPTURED_ERROR,
        WRITE_BUFFER,
        SHADER_COMPILATION,
        DEVICE_LOST,
        NATIVE_LIB,
        INIT,
    }

    data class Entry(
        val monotonicMs: Long,
        val category: Category,
        val label: String,
        val message: String,
    )

    private val lock = Any()
    private val entries = ArrayDeque<Entry>(CAPACITY)
    private val seenWriteBufferLabels = mutableSetOf<String>()

    /**
     * Optional persistence hook, invoked with each entry as it is recorded.
     * The buffer itself is process memory only — a native kill takes it with
     * the process — so the app attaches a disk-backed sink at startup and the
     * next process can still read the breadcrumbs back. Invoked outside the
     * lock and failure-isolated: a broken sink never breaks recording.
     */
    @Volatile
    private var entrySink: ((Entry) -> Unit)? = null

    fun setEntrySink(sink: ((Entry) -> Unit)?) {
        entrySink = sink
    }

    private fun emitToSink(entry: Entry) {
        try {
            entrySink?.invoke(entry)
        } catch (_: Exception) {
            // Diagnostics persistence is best-effort; recording must not fail with it.
        }
    }

    fun record(category: Category, label: String, message: String) {
        val entry = synchronized(lock) {
            if (entries.size == CAPACITY) entries.removeFirst()
            Entry(monotonicClockMs(), category, label, message).also { entries.addLast(it) }
        }
        emitToSink(entry)
    }

    /**
     * Records a `Queue.WriteBuffer` label the first time it is seen only.
     * The tile/bubble uniform writes run per tile per frame; logging every
     * call would evict every real error from a 32-entry buffer within a
     * second. The label inventory is the diagnostic value, so each distinct
     * label is captured exactly once.
     */
    fun recordWriteBufferLabel(label: String) {
        val entry = synchronized(lock) {
            if (!seenWriteBufferLabels.add(label)) return
            if (entries.size == CAPACITY) entries.removeFirst()
            Entry(monotonicClockMs(), Category.WRITE_BUFFER, label, "Queue.WriteBuffer label seen")
                .also { entries.addLast(it) }
        }
        emitToSink(entry)
    }

    /** Oldest-first copy of the current contents. */
    fun snapshot(): List<Entry> = synchronized(lock) { entries.toList() }

    val size: Int get() = synchronized(lock) { entries.size }

    fun clear() = synchronized(lock) {
        entries.clear()
        seenWriteBufferLabels.clear()
    }

    companion object {
        const val CAPACITY = 32

        /** Process-wide buffer the renderer writes into and the crash handler reads. */
        val shared = WebGpuDiagnosticRingBuffer()
    }
}
