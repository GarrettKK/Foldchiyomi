package eu.kanade.tachiyomi.crash.recovery

import ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File

/**
 * Disk persistence for the WebGPU diagnostic breadcrumbs
 * ([WebGpuDiagnosticRingBuffer.Entry]), which otherwise live only in
 * process memory: a native/GPU kill or a system process kill takes the
 * in-memory ring buffer with it, so the next process's crash export had
 * nothing to show (crash report #9, Dec 17, 2026).
 *
 * Entries are appended as JSON lines to `filesDir/[FILE_NAME]` in the same
 * field shape the crash report uses, capped at [MAX_ENTRIES] lines with the
 * oldest dropped. App-private storage only — nothing leaves the device
 * unless the user exports a crash report. All operations are best-effort
 * and never throw: diagnostics must not become a failure mode of their own.
 *
 * Note: `monotonicMs` values come from the recording process's monotonic
 * clock, so entries read back after a restart are ordered correctly
 * relative to each other but their timestamps are not comparable to the
 * new process's clock.
 */
class WebGpuDiagnosticLogStore(
    private val file: File,
    private val maxEntries: Int = MAX_ENTRIES,
) {

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    /** Appends one entry, then trims the file back to the newest [maxEntries] lines. */
    fun append(entry: WebGpuDiagnosticRingBuffer.Entry) {
        synchronized(lock) {
            try {
                file.parentFile?.mkdirs()
                file.appendText(encodeLine(entry) + "\n")
                trimToCap()
            } catch (_: Exception) {
                // Best-effort: a failed breadcrumb write is dropped, never surfaced.
            }
        }
    }

    /** All persisted entries, oldest first. Unparseable lines are skipped. */
    fun readEntries(): List<WebGpuDiagnosticRingBuffer.Entry> {
        synchronized(lock) {
            val lines = try {
                if (file.isFile) file.readLines() else return emptyList()
            } catch (_: Exception) {
                return emptyList()
            }
            return lines.mapNotNull { decodeLine(it) }.takeLast(maxEntries)
        }
    }

    private fun trimToCap() {
        val lines = file.readLines().filter { it.isNotBlank() }
        if (lines.size > maxEntries) {
            file.writeText(lines.takeLast(maxEntries).joinToString(separator = "\n", postfix = "\n"))
        }
    }

    private fun encodeLine(entry: WebGpuDiagnosticRingBuffer.Entry): String {
        val obj = buildJsonObject {
            put("monotonicMs", entry.monotonicMs)
            put("category", entry.category.name)
            put("label", entry.label)
            put("message", entry.message)
        }
        return json.encodeToString(JsonElement.serializer(), obj)
    }

    private fun decodeLine(line: String): WebGpuDiagnosticRingBuffer.Entry? {
        if (line.isBlank()) return null
        return try {
            val obj = json.parseToJsonElement(line) as? JsonObject ?: return null
            WebGpuDiagnosticRingBuffer.Entry(
                monotonicMs = obj["monotonicMs"]?.jsonPrimitive?.long ?: return null,
                category = WebGpuDiagnosticRingBuffer.Category.valueOf(
                    obj["category"]?.jsonPrimitive?.content ?: return null,
                ),
                label = obj["label"]?.jsonPrimitive?.content ?: "",
                message = obj["message"]?.jsonPrimitive?.content ?: "",
            )
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val MAX_ENTRIES = 256
        const val FILE_NAME = "webgpu_diagnostic_breadcrumbs.jsonl"

        fun fromContext(context: android.content.Context): WebGpuDiagnosticLogStore =
            WebGpuDiagnosticLogStore(File(context.filesDir, FILE_NAME))
    }
}
