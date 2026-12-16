package eu.kanade.tachiyomi.data.sync

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test

/**
 * H1 forward-compatibility tests for [SyncMerger]: unknown fields written by
 * a newer build must survive merges across all 4 merge sites (manga, chapter,
 * category, tombstone) and through a full [SyncFileCodec.decode] →
 * [SyncMerger.merge] + [SyncMerger.mergeLibrary] → [SyncFileCodec.encode]
 * round-trip.
 */
class SyncMergerUnknownFieldsTest {

    @Test
    fun `mergeLibraryEntry preserves remote unknownFields when local unknownFields is empty`() {
        val remoteUnknown = mapOf(
            "futureFlag" to JsonPrimitive(true),
            "futureRating" to JsonPrimitive(5),
        )
        val local = SyncLibraryEntry(
            sourceId = 1L,
            sourceName = "Src",
            sourceLang = "en",
            url = "/manga/1",
            title = "Title",
            favoriteAt = 1_000L,
        )
        val remote = local.copy(
            favoriteAt = 900L,
            unknownFields = remoteUnknown,
        )

        val result = SyncMerger.mergeLibrary(
            localManga = listOf(local),
            localCategories = emptyList(),
            remoteManga = listOf(remote),
            remoteCategories = emptyList(),
            remoteTombstones = emptyList(),
            published = SyncPublishedState(),
            now = T_NOW,
        )

        result.manga.single().unknownFields shouldBe remoteUnknown
    }

    @Test
    fun `mergeLibraryEntry unions disjoint unknownFields and lets local win on collision`() {
        val local = SyncLibraryEntry(
            sourceId = 1L,
            sourceName = "Src",
            sourceLang = "en",
            url = "/manga/1",
            title = "Title",
            favoriteAt = 1_000L,
            unknownFields = mapOf(
                "shared" to JsonPrimitive("local-val"),
                "localOnly" to JsonPrimitive(1),
            ),
        )
        val remote = local.copy(
            unknownFields = mapOf(
                "shared" to JsonPrimitive("remote-val"),
                "remoteOnly" to JsonPrimitive(2),
            ),
        )

        val result = SyncMerger.mergeLibrary(
            localManga = listOf(local),
            localCategories = emptyList(),
            remoteManga = listOf(remote),
            remoteCategories = emptyList(),
            remoteTombstones = emptyList(),
            published = SyncPublishedState(),
            now = T_NOW,
        )

        result.manga.single().unknownFields shouldBe mapOf(
            "shared" to JsonPrimitive("local-val"),
            "localOnly" to JsonPrimitive(1),
            "remoteOnly" to JsonPrimitive(2),
        )
    }

    @Test
    fun `mergeEntry preserves remote unknownFields when local wins readAt or ties with higher page`() {
        val remoteUnknown = mapOf("futureChapterMeta" to JsonPrimitive("v3"))
        val localNewer = SyncChapterEntry(
            mangaId = 10L,
            url = "/ch/1",
            read = false,
            lastPageRead = 5,
            readAt = T_LATER.toString(),
        )
        val remoteOlder = SyncChapterEntry(
            mangaId = 10L,
            url = "/ch/1",
            read = false,
            lastPageRead = 2,
            readAt = T_EARLIER.toString(),
            unknownFields = remoteUnknown,
        )

        SyncMerger.merge(listOf(localNewer), listOf(remoteOlder)).single().unknownFields shouldBe remoteUnknown

        // Equal readAt tie with higher local page: local wins, remote unknownFields still survive.
        val localTieWinner = localNewer.copy(
            readAt = T_EARLIER.toString(),
            lastPageRead = 8,
            unknownFields = mapOf("shared" to JsonPrimitive("local")),
        )
        val remoteTieLoser = remoteOlder.copy(
            lastPageRead = 3,
            unknownFields = mapOf(
                "shared" to JsonPrimitive("remote"),
                "remoteExtra" to JsonPrimitive(99),
            ),
        )
        SyncMerger.merge(listOf(localTieWinner), listOf(remoteTieLoser)).single().unknownFields shouldBe mapOf(
            "shared" to JsonPrimitive("local"),
            "remoteExtra" to JsonPrimitive(99),
        )
    }

    @Test
    fun `mergeLibrary preserves remote unknownFields on shared category when local wins or ties`() {
        val remoteUnknown = mapOf("futureColor" to JsonPrimitive("vermilion"))
        val localCat = SyncCategoryEntry(name = "Reading", order = 0L, flags = 0L)
        val remoteCat = SyncCategoryEntry(
            name = "Reading",
            order = 0L,
            flags = 0L,
            updatedAt = T_EARLIER.toString(),
            unknownFields = remoteUnknown,
        )

        // Local is stamped with T_NOW (> T_EARLIER), so local wins.
        val localWins = SyncMerger.mergeLibrary(
            localManga = emptyList(),
            localCategories = listOf(localCat),
            remoteManga = emptyList(),
            remoteCategories = listOf(remoteCat),
            remoteTombstones = emptyList(),
            published = SyncPublishedState(),
            now = T_NOW,
        )
        localWins.categories.single().unknownFields shouldBe remoteUnknown

        // Tie on updatedAt (local unchanged since published at T_EARLIER): local wins tie, remote unknownFields survive.
        val tieResult = SyncMerger.mergeLibrary(
            localManga = emptyList(),
            localCategories = listOf(localCat),
            remoteManga = emptyList(),
            remoteCategories = listOf(remoteCat),
            remoteTombstones = emptyList(),
            published = SyncPublishedState(
                categories = mapOf("Reading" to SyncCategoryEntry("Reading", 0L, 0L, T_EARLIER.toString())),
            ),
            now = T_NOW,
        )
        tieResult.categories.single().unknownFields shouldBe remoteUnknown
    }

    @Test
    fun `mergeLibrary preserves tombstone unknownFields when a newer minted tombstone supersedes remote`() {
        val remoteUnknown = mapOf("reason" to JsonPrimitive("archived"))
        val remoteTombstone = SyncTombstone(
            kind = SyncTombstone.Kind.MANGA,
            sourceId = 1L,
            url = "/deleted/book",
            deletedAt = T_EARLIER.toString(),
            unknownFields = remoteUnknown,
        )
        // Published had the book, local no longer has it -> merger mints a newer tombstone at T_NOW.
        val result = SyncMerger.mergeLibrary(
            localManga = emptyList(),
            localCategories = emptyList(),
            remoteManga = emptyList(),
            remoteCategories = emptyList(),
            remoteTombstones = listOf(remoteTombstone),
            published = SyncPublishedState(mangaKeys = setOf(SyncMangaKey(1L, "/deleted/book"))),
            now = T_NOW,
        )

        val mergedTombstone = result.tombstones.single()
        mergedTombstone.deletedAt shouldBe T_NOW.toString()
        mergedTombstone.unknownFields shouldBe remoteUnknown
    }

    @Test
    fun `full H1 round-trip decode to merge to encode retains unknown keys at all 5 levels`() {
        val raw = """
            {
              "version": 2,
              "futureTop": "keep-top",
              "chapters": [
                {
                  "mangaId": 1,
                  "url": "/ch/1",
                  "read": false,
                  "lastPageRead": 2,
                  "readAt": "${T_EARLIER}",
                  "futureChapter": 42
                }
              ],
              "manga": [
                {
                  "sourceId": 5,
                  "sourceName": "Src",
                  "sourceLang": "en",
                  "url": "/book/1",
                  "title": "Book 1",
                  "favoriteAt": 1000,
                  "categories": ["Reading"],
                  "futureManga": {"nested": true}
                }
              ],
              "categories": [
                {
                  "name": "Reading",
                  "order": 0,
                  "flags": 0,
                  "updatedAt": "${T_EARLIER}",
                  "futureCategory": "badge"
                }
              ],
              "tombstones": [
                {
                  "kind": "manga",
                  "sourceId": 5,
                  "url": "/book/deleted",
                  "deletedAt": "${T_EARLIER}",
                  "futureTombstone": "v3-note"
                }
              ]
            }
        """.trimIndent()

        val decoded = SyncFileCodec.decode(raw).shouldBeInstanceOf<SyncFileCodec.ParseResult.Ok>().data

        // Local DB-like state has empty unknownFields on every entity and newer clocks so local wins merges.
        val localChapters = listOf(
            SyncChapterEntry(
                mangaId = 1L,
                url = "/ch/1",
                read = true,
                lastPageRead = 10,
                readAt = T_LATER.toString(),
            ),
        )
        val localManga = listOf(
            SyncLibraryEntry(
                sourceId = 5L,
                sourceName = "Src",
                sourceLang = "en",
                url = "/book/1",
                title = "Book 1",
                favoriteAt = 1_000L,
                categories = listOf("Reading"),
            ),
        )
        val localCategories = listOf(SyncCategoryEntry(name = "Reading", order = 0L, flags = 0L))

        val mergedChapters = SyncMerger.merge(localChapters, decoded.chapters)
        val mergedLibrary = SyncMerger.mergeLibrary(
            localManga = localManga,
            localCategories = localCategories,
            remoteManga = decoded.manga,
            remoteCategories = decoded.categories,
            remoteTombstones = decoded.tombstones,
            published = SyncPublishedState(mangaKeys = setOf(SyncMangaKey(5L, "/book/deleted"))),
            now = T_NOW,
        )

        val reEncoded = SyncFileCodec.encode(
            SyncFileData(
                chapters = mergedChapters,
                manga = mergedLibrary.manga,
                categories = mergedLibrary.categories,
                tombstones = mergedLibrary.tombstones,
                unknownFields = decoded.unknownFields,
            ),
        )

        val root = Json.parseToJsonElement(reEncoded).jsonObject
        root["futureTop"] shouldBe JsonPrimitive("keep-top")
        root["chapters"]!!.jsonArray.single().jsonObject["futureChapter"] shouldBe JsonPrimitive(42)
        root["manga"]!!.jsonArray.single().jsonObject["futureManga"] shouldBe
            JsonObject(mapOf("nested" to JsonPrimitive(true)))
        root["categories"]!!.jsonArray.single().jsonObject["futureCategory"] shouldBe JsonPrimitive("badge")
        root["tombstones"]!!.jsonArray.single().jsonObject["futureTombstone"] shouldBe JsonPrimitive("v3-note")
    }

    private companion object {
        val T_EARLIER: Instant = Instant.parse("2026-06-01T10:00:00Z")
        val T_LATER: Instant = Instant.parse("2026-06-01T11:00:00Z")
        val T_NOW: Instant = Instant.parse("2026-06-01T12:00:00Z")
    }
}
