package eu.kanade.tachiyomi.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * Encodes and decodes the `inkcurl-sync.json` file body.
 *
 * Decoding never throws: a blank file is [ParseResult.Empty] (a fresh sync
 * file, safe to overwrite with the merged state), and anything unparseable is
 * [ParseResult.Corrupt] (the caller must leave local data untouched and must
 * not overwrite the file — its contents, however broken, are the only copy
 * of whatever the other device last wrote).
 *
 * H1 — unknown-field preservation: a plain serializable data class drops
 * any key it does not know, so a field written by a newer build would be
 * stripped by this build's next decode→encode pass. To prevent that, decode
 * also parses the raw text into a [JsonElement] tree, extracts the keys that
 * are not part of the known schema (at the top level and per element of
 * each list), and carries them on the model objects in `@Transient`
 * `unknownFields` maps. Encode serializes normally, then merges those
 * stored keys back into the resulting tree; on a collision the known
 * serialized key wins, so a field this build does know is never shadowed
 * by a stale captured copy.
 */
object SyncFileCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private val topLevelKnown = setOf("version", "chapters", "manga", "categories", "tombstones")
    private val chapterKnown = setOf(
        "mangaId", "url", "read", "lastPageRead", "readAt", "bookmark", "bookmarkUpdatedAt",
    )
    private val mangaKnown = setOf(
        "sourceId", "sourceName", "sourceLang", "url", "title", "thumbnailUrl",
        "favoriteAt", "categories", "userEdits", "categoriesUpdatedAt",
    )
    private val categoryKnown = setOf("name", "order", "flags", "updatedAt")
    private val tombstoneKnown = setOf("kind", "sourceId", "url", "name", "deletedAt")

    private fun JsonObject.hasUnknownKeys(known: Set<String>): Boolean =
        keys.any { it !in known }

    private fun JsonObject.unknownKeys(known: Set<String>): Map<String, JsonElement> =
        filterKeys { it !in known }

    private inline fun <T> attachUnknowns(
        entries: List<T>,
        arrayElement: JsonElement?,
        known: Set<String>,
        copyWithUnknowns: (T, Map<String, JsonElement>) -> T,
    ): List<T> {
        val array = arrayElement as? JsonArray ?: return entries
        var hasAny = false
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            if (obj.hasUnknownKeys(known)) {
                hasAny = true
                break
            }
        }
        if (!hasAny) return entries
        var objectIndex = 0
        var updated: MutableList<T>? = null
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val index = objectIndex++
            if (index >= entries.size) break
            if (obj.hasUnknownKeys(known)) {
                val unknown = obj.unknownKeys(known)
                val target = updated ?: entries.toMutableList().also { updated = it }
                target[index] = copyWithUnknowns(entries[index], unknown)
            }
        }
        return updated ?: entries
    }

    /** Merge [unknown] into this object; keys already present (known, serialized) win. */
    private fun JsonObject.mergedWith(unknown: Map<String, JsonElement>): JsonObject {
        if (unknown.isEmpty()) return this
        return buildJsonObject {
            for ((key, value) in this@mergedWith) put(key, value)
            for ((key, value) in unknown) {
                if (key !in this@mergedWith) put(key, value)
            }
        }
    }

    private inline fun <T> mergeList(
        tree: JsonObject,
        key: String,
        entries: List<T>,
        unknownsOf: (T) -> Map<String, JsonElement>,
    ): JsonObject {
        if (entries.none { unknownsOf(it).isNotEmpty() }) return tree
        val array = tree[key] as? JsonArray ?: return tree
        val merged = JsonArray(
            array.mapIndexed { index, element ->
                val obj = element as? JsonObject ?: return@mapIndexed element
                val unknown = entries.getOrNull(index)?.let(unknownsOf) ?: emptyMap()
                obj.mergedWith(unknown)
            },
        )
        return buildJsonObject {
            for ((k, v) in tree) put(k, if (k == key) merged else v)
        }
    }

    private fun hasAnyUnknownFields(data: SyncFileData): Boolean =
        data.unknownFields.isNotEmpty() ||
            data.chapters.any { it.unknownFields.isNotEmpty() } ||
            data.manga.any { it.unknownFields.isNotEmpty() } ||
            data.categories.any { it.unknownFields.isNotEmpty() } ||
            data.tombstones.any { it.unknownFields.isNotEmpty() }

    fun encode(data: SyncFileData): String {
        if (!hasAnyUnknownFields(data)) {
            return json.encodeToString(SyncFileData.serializer(), data)
        }
        var tree = json.encodeToJsonElement(SyncFileData.serializer(), data) as JsonObject
        tree = mergeList(tree, "chapters", data.chapters) { it.unknownFields }
        tree = mergeList(tree, "manga", data.manga) { it.unknownFields }
        tree = mergeList(tree, "categories", data.categories) { it.unknownFields }
        tree = mergeList(tree, "tombstones", data.tombstones) { it.unknownFields }
        tree = tree.mergedWith(data.unknownFields)
        return json.encodeToString(JsonElement.serializer(), tree)
    }

    fun decode(raw: String?): ParseResult {
        if (raw.isNullOrBlank()) return ParseResult.Empty
        return try {
            val tree = json.parseToJsonElement(raw) as? JsonObject
                ?: return ParseResult.Corrupt
            val data = json.decodeFromJsonElement(SyncFileData.serializer(), tree)
            // Older files upgrade on read: the in-memory shape is always the
            // current version (a v1 file simply has no library lists yet).
            // The file on disk keeps its version until the next write, which
            // always writes the current one.
            val chapters = attachUnknowns(data.chapters, tree["chapters"], chapterKnown) { entry, unknown ->
                entry.copy(unknownFields = unknown)
            }
            val manga = attachUnknowns(data.manga, tree["manga"], mangaKnown) { entry, unknown ->
                entry.copy(unknownFields = unknown)
            }
            val categories = attachUnknowns(data.categories, tree["categories"], categoryKnown) { entry, unknown ->
                entry.copy(unknownFields = unknown)
            }
            val tombstones = attachUnknowns(data.tombstones, tree["tombstones"], tombstoneKnown) { entry, unknown ->
                entry.copy(unknownFields = unknown)
            }
            val topUnknowns = if (tree.hasUnknownKeys(topLevelKnown)) {
                tree.unknownKeys(topLevelKnown)
            } else {
                emptyMap()
            }
            val withUnknowns = if (
                data.version == SyncFileData.CURRENT_VERSION &&
                chapters === data.chapters &&
                manga === data.manga &&
                categories === data.categories &&
                tombstones === data.tombstones &&
                topUnknowns.isEmpty()
            ) {
                data
            } else {
                data.copy(
                    version = SyncFileData.CURRENT_VERSION,
                    chapters = chapters,
                    manga = manga,
                    categories = categories,
                    tombstones = tombstones,
                    unknownFields = topUnknowns,
                )
            }
            ParseResult.Ok(withUnknowns)
        } catch (e: Exception) {
            ParseResult.Corrupt
        }
    }

    sealed interface ParseResult {
        data class Ok(val data: SyncFileData) : ParseResult
        data object Empty : ParseResult
        data object Corrupt : ParseResult
    }
}
