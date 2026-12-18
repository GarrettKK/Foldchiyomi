package eu.kanade.tachiyomi.crash.recovery

import ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Writes crash reports to `filesDir/crash_reports/crash_<epoch>.json` and
 * renders the shareable Markdown crash document from them.
 *
 * A report bundles the exception, the latest [ReaderSessionSnapshot] and the
 * WebGPU diagnostic ring buffer, so one exported file carries the whole
 * Anchor 1 picture. Only the newest [MAX_REPORTS] reports are retained.
 * Plain `java.io` + kotlinx-json only, so pruning/rendering is JVM-testable.
 */
class CrashReportWriter(private val reportsDir: File) {

    private val json = Json { prettyPrint = true }

    fun writeCrashReport(
        epochMs: Long,
        threadName: String,
        throwable: Throwable?,
        snapshot: ReaderSessionSnapshot?,
        ringEntries: List<WebGpuDiagnosticRingBuffer.Entry>,
        fallbackNote: String? = null,
    ): File? {
        return try {
            reportsDir.mkdirs()
            val file = File(reportsDir, "crash_$epochMs.json")
            file.writeText(
                json.encodeToString(
                    JsonElement.serializer(),
                    buildReport(epochMs, threadName, throwable, snapshot, ringEntries, fallbackNote),
                ),
            )
            prune()
            file
        } catch (e: Exception) {
            null
        }
    }

    fun buildReport(
        epochMs: Long,
        threadName: String,
        throwable: Throwable?,
        snapshot: ReaderSessionSnapshot?,
        ringEntries: List<WebGpuDiagnosticRingBuffer.Entry>,
        fallbackNote: String? = null,
    ): JsonObject = buildJsonObject {
        put("epochMs", epochMs)
        put("thread", threadName)
        put("exception", throwable?.stackTraceToString() ?: "")
        put("exceptionCaptured", throwable != null)
        if (throwable == null) {
            // Never leave the exception blank without saying why: a report
            // with no captured exception must not masquerade as a real crash
            // report with missing data (crash report #9, Dec 17, 2026).
            put("exceptionNote", fallbackNote ?: NO_EXCEPTION_NOTE)
        }
        put("crashInWebGpu", CrashRecoveryPolicy.isWebGpuCrash(threadName, throwable))
        if (snapshot != null) {
            put("sessionSnapshot", json.parseToJsonElement(ReaderSessionSnapshotCodec.encode(snapshot)))
        }
        put(
            "webgpuDiagnostics",
            buildJsonArray {
                for (entry in ringEntries) {
                    add(
                        buildJsonObject {
                            put("monotonicMs", entry.monotonicMs)
                            put("category", entry.category.name)
                            put("label", entry.label)
                            put("message", entry.message)
                        },
                    )
                }
            },
        )
    }

    /** Deletes all but the newest [MAX_REPORTS] `crash_*.json` files (epoch in the name sorts chronologically). */
    fun prune() {
        val reports = reportFiles()
        if (reports.size <= MAX_REPORTS) return
        reports.dropLast(MAX_REPORTS).forEach { it.delete() }
    }

    fun reportFiles(): List<File> =
        reportsDir.listFiles { file -> file.isFile && file.name.startsWith("crash_") && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()

    fun latestReport(): File? = reportFiles().lastOrNull()

    companion object {
        const val MAX_REPORTS = 5

        /** Note rendered when a report legitimately has no exception (e.g. a Dawn device-lost flush). */
        const val NO_EXCEPTION_NOTE = "No exception was captured for this report."

        /**
         * Note for a report synthesized at export time because no crash file
         * was written: the death happened below the Java layer, so there is
         * no stack trace to show and the blank sections are expected, not lost.
         */
        const val FALLBACK_REPORT_NOTE = "No exception was captured. This report was synthesized at " +
            "export time because no crash file was written — the process most likely died below " +
            "the Java layer (native crash or system process kill), so no Java stack trace exists."

        fun reportsDir(context: android.content.Context): File = File(context.filesDir, "crash_reports")

        fun fromContext(context: android.content.Context): CrashReportWriter =
            CrashReportWriter(reportsDir(context))

        /**
         * Renders a crash report JSON (as written by [writeCrashReport]) as a
         * human-readable Markdown document for sharing. Tolerant of missing
         * sections — a partial report still exports what it has.
         */
        fun renderMarkdown(reportJson: String, appVersion: String): String {
            val root = try {
                Json.parseToJsonElement(reportJson) as? JsonObject
            } catch (e: Exception) {
                null
            }
            if (root == null) return "# InkCurl crash report\n\n_Unparseable crash report._\n"
            fun field(name: String): String =
                (root[name] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val snapshot = root["sessionSnapshot"] as? JsonObject
            fun snap(name: String): String =
                (snapshot?.get(name) as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val diagnostics = root["webgpuDiagnostics"] as? kotlinx.serialization.json.JsonArray
            return buildString {
                appendLine("# InkCurl crash report")
                appendLine()
                appendLine("- App version: $appVersion")
                appendLine("- Crash epoch (ms): ${field("epochMs")}")
                appendLine("- Thread: ${field("thread")}")
                appendLine("- Attributed to WebGPU viewer: ${field("crashInWebGpu")}")
                appendLine()
                appendLine("## Reader session snapshot")
                appendLine()
                if (snapshot == null) {
                    appendLine("_No snapshot was available._")
                } else {
                    appendLine("- Manga ID: ${snap("mangaId")}")
                    appendLine("- Chapter ID: ${snap("chapterId")}")
                    appendLine("- Page index: ${snap("pageIndex")}")
                    appendLine("- Viewer mode: ${snap("viewerMode")}")
                    appendLine("- Posture bucket: ${snap("postureBucket")}")
                    appendLine("- Clean exit: ${snap("cleanExit")}")
                    appendLine("- Consecutive WebGPU crashes: ${snap("consecutiveWebGpuCrashes")}")
                    appendLine("- Snapshot time (UTC epoch ms): ${snap("timestampUtc")}")
                }
                appendLine()
                appendLine("## Exception")
                appendLine()
                val exception = field("exception")
                if (exception.isBlank()) {
                    // Say plainly why there is no stack trace instead of
                    // rendering an empty block that looks like lost data.
                    val note = field("exceptionNote").ifBlank { NO_EXCEPTION_NOTE }
                    appendLine("_${note}_")
                } else {
                    appendLine("```")
                    appendLine(exception)
                    appendLine("```")
                }
                appendLine()
                appendLine("## WebGPU diagnostic ring buffer")
                appendLine()
                if (diagnostics.isNullOrEmpty()) {
                    appendLine("_No diagnostic entries were captured._")
                } else {
                    appendLine("| monotonic ms | category | label | message |")
                    appendLine("| --- | --- | --- | --- |")
                    for (element in diagnostics) {
                        val entry = element as? JsonObject ?: continue
                        fun cell(name: String): String =
                            ((entry[name] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "")
                                .replace("|", "\\|")
                        appendLine("| ${cell("monotonicMs")} | ${cell("category")} | ${cell("label")} | ${cell("message")} |")
                    }
                }
            }
        }
    }
}
