package eu.kanade.tachiyomi.crash.recovery

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * Encode/decode for [ReaderSessionSnapshot], mirroring the Sync Hardening H1
 * codec pattern: decoding never throws (blank → [ParseResult.Empty],
 * unparseable → [ParseResult.Corrupt]) and unknown top-level keys are
 * captured on decode and merged back on encode, with known serialized keys
 * winning on collision.
 */
object ReaderSessionSnapshotCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        // Encode defaults explicitly: a zero counter (e.g.
        // consecutiveWebGpuCrashes = 0) is real information in a crash
        // report, and the default kotlinx behaviour of omitting
        // default-valued fields rendered it as a blank (crash report #9).
        encodeDefaults = true
    }

    private val knownKeys = setOf(
        "schemaVersion", "mangaId", "chapterId", "pageIndex", "viewerMode",
        "postureBucket", "cleanExit", "consecutiveWebGpuCrashes", "timestampUtc",
        "lastCrashInWebGpu",
    )

    fun encode(snapshot: ReaderSessionSnapshot): String {
        val tree = json.encodeToJsonElement(ReaderSessionSnapshot.serializer(), snapshot) as JsonObject
        if (snapshot.unknownFields.isEmpty()) {
            return json.encodeToString(JsonElement.serializer(), tree)
        }
        val merged = buildJsonObject {
            for ((key, value) in tree) put(key, value)
            for ((key, value) in snapshot.unknownFields) {
                if (key !in tree) put(key, value)
            }
        }
        return json.encodeToString(JsonElement.serializer(), merged)
    }

    fun decode(raw: String?): ParseResult {
        if (raw.isNullOrBlank()) return ParseResult.Empty
        return try {
            val data = json.decodeFromString(ReaderSessionSnapshot.serializer(), raw)
            val tree = json.parseToJsonElement(raw) as? JsonObject ?: return ParseResult.Corrupt
            val unknown = tree.filterKeys { it !in knownKeys }
            ParseResult.Ok(if (unknown.isEmpty()) data else data.copy(unknownFields = unknown))
        } catch (e: Exception) {
            ParseResult.Corrupt
        }
    }

    sealed interface ParseResult {
        data class Ok(val snapshot: ReaderSessionSnapshot) : ParseResult
        data object Empty : ParseResult
        data object Corrupt : ParseResult
    }
}
