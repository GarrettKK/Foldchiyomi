package eu.kanade.tachiyomi.crash.recovery

import android.content.Context
import ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Uncaught-exception handler for crash recovery (Extension Track, Anchor 1).
 *
 * Installed in `App.onCreate` BEFORE the existing [eu.kanade.tachiyomi.crash.GlobalExceptionHandler],
 * so the chain on a crash is: GlobalExceptionHandler (launches CrashActivity)
 * → this handler (flushes the crash report) → the platform default handler.
 * Flushing is synchronous and best-effort: the process is dying, so any
 * failure here is swallowed and the chain still runs.
 *
 * The flush does three things:
 * 1. marks the session snapshot `cleanExit = false` and advances the
 *    crash-loop counter via [CrashRecoveryPolicy];
 * 2. writes `crash_<epoch>.json` (exception + snapshot + ring buffer) into
 *    `filesDir/crash_reports/`, retaining the latest 5;
 * 3. delegates to the previous handler.
 */
class InkCurlCrashHandler(
    private val snapshotStore: ReaderSessionSnapshotStore,
    private val reportWriter: CrashReportWriter,
    private val previousHandler: Thread.UncaughtExceptionHandler?,
    private val nowUtc: () -> Long = { System.currentTimeMillis() },
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, exception: Throwable) {
        try {
            flushCrash(thread.name, exception)
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "InkCurlCrashHandler failed to flush crash report" }
        } finally {
            previousHandler?.uncaughtException(thread, exception)
        }
    }

    /** Synchronous flush, also callable from the Dawn device-lost path. Never throws. */
    fun flushCrash(threadName: String, throwable: Throwable?) {
        val now = nowUtc()
        val inWebGpu = CrashRecoveryPolicy.isWebGpuCrash(threadName, throwable)
        val snapshot = snapshotStore.update { current ->
            current.copy(
                cleanExit = false,
                consecutiveWebGpuCrashes = CrashRecoveryPolicy.nextConsecutiveWebGpuCrashes(
                    previous = current.consecutiveWebGpuCrashes,
                    crashedInWebGpu = inWebGpu,
                    cleanRenderOrExit = false,
                ),
                lastCrashInWebGpu = inWebGpu,
                timestampUtc = now,
            )
        } ?: ReaderSessionSnapshot(
            cleanExit = false,
            consecutiveWebGpuCrashes = if (inWebGpu) 1 else 0,
            lastCrashInWebGpu = inWebGpu,
            timestampUtc = now,
        )
        reportWriter.writeCrashReport(
            epochMs = now,
            threadName = threadName,
            throwable = throwable,
            snapshot = snapshot,
            ringEntries = WebGpuDiagnosticRingBuffer.shared.snapshot(),
        )
    }

    companion object {
        @Volatile
        private var installed: InkCurlCrashHandler? = null

        fun install(context: Context) {
            if (installed != null) return
            val appContext = context.applicationContext
            // Persist WebGPU breadcrumbs as they are recorded: the ring
            // buffer is process memory only, and a native kill would take
            // the evidence with it (crash report #9, Dec 17, 2026).
            val breadcrumbStore = WebGpuDiagnosticLogStore.fromContext(appContext)
            WebGpuDiagnosticRingBuffer.shared.setEntrySink { entry -> breadcrumbStore.append(entry) }
            val handler = InkCurlCrashHandler(
                snapshotStore = ReaderSessionSnapshotStore.fromContext(appContext),
                reportWriter = CrashReportWriter.fromContext(appContext),
                previousHandler = Thread.getDefaultUncaughtExceptionHandler(),
            )
            installed = handler
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }

        /**
         * Called when Dawn reports the device lost (fatal for the WebGPU
         * viewer, though the process lives on): counts it toward the
         * crash-loop guard and leaves a crash report, so repeated device
         * losses steer the next cold start toward Safe 2D Mode.
         */
        fun notifyWebGpuDeviceLost(context: Context) {
            try {
                val appContext = context.applicationContext
                val handler = installed ?: InkCurlCrashHandler(
                    snapshotStore = ReaderSessionSnapshotStore.fromContext(appContext),
                    reportWriter = CrashReportWriter.fromContext(appContext),
                    previousHandler = null,
                )
                handler.flushCrash("WebGPU-DeviceLost", null)
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to record WebGPU device loss" }
            }
        }
    }
}

/** Process-lifetime Safe 2D Mode flag, set by the recovery sheet for one session. */
object CrashRecoverySession {
    @Volatile
    var safeModeActive: Boolean = false
}
