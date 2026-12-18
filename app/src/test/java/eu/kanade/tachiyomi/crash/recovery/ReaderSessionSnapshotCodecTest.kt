package eu.kanade.tachiyomi.crash.recovery

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Snapshot round-trip (Anchor 1): encode→decode preserves every field,
 * unknown fields survive the round trip (H1 pattern), corrupt input is
 * reported instead of throwing, and the file store's temp+rename write
 * round-trips through disk.
 */
class ReaderSessionSnapshotCodecTest {

    private val full = ReaderSessionSnapshot(
        schemaVersion = ReaderSessionSnapshot.CURRENT_SCHEMA_VERSION,
        mangaId = 123L,
        chapterId = 456L,
        pageIndex = 17,
        viewerMode = "RIGHT_TO_LEFT/WEBGPU",
        postureBucket = ReaderPostureBucket.COVER_NARROW,
        cleanExit = false,
        consecutiveWebGpuCrashes = 2,
        timestampUtc = 1_799_999_999_000L,
        lastCrashInWebGpu = true,
    )

    @Test
    fun `encode then decode preserves all fields`() {
        val decoded = ReaderSessionSnapshotCodec.decode(ReaderSessionSnapshotCodec.encode(full))

        decoded shouldBe ReaderSessionSnapshotCodec.ParseResult.Ok(full)
    }

    @Test
    fun `default-valued fields are serialized instead of omitted`() {
        // A zero crash counter is real information in a crash report; the
        // serializer must print it, not drop it as a default (report #9).
        val defaults = ReaderSessionSnapshot(cleanExit = false)

        val encoded = ReaderSessionSnapshotCodec.encode(defaults)

        encoded shouldContain "\"consecutiveWebGpuCrashes\": 0"
        encoded shouldContain "\"lastCrashInWebGpu\": false"
        ReaderSessionSnapshotCodec.decode(encoded) shouldBe
            ReaderSessionSnapshotCodec.ParseResult.Ok(defaults)
    }

    @Test
    fun `unknown fields survive a decode-encode round trip`() {
        val withUnknown = full.copy(
            unknownFields = mapOf("futureField" to JsonPrimitive("from-a-newer-build")),
        )

        val encoded = ReaderSessionSnapshotCodec.encode(withUnknown)
        val decoded = ReaderSessionSnapshotCodec.decode(encoded)

        decoded shouldBe ReaderSessionSnapshotCodec.ParseResult.Ok(withUnknown)
        // And re-encoding the decoded value keeps the unknown key.
        ReaderSessionSnapshotCodec.encode(
            (decoded as ReaderSessionSnapshotCodec.ParseResult.Ok).snapshot,
        ) shouldBe encoded
    }

    @Test
    fun `decoding foreign json captures its unknown keys`() {
        val raw = """{"mangaId": 5, "chapterId": 6, "brandNew": true}"""

        val result = ReaderSessionSnapshotCodec.decode(raw)

        val ok = result as ReaderSessionSnapshotCodec.ParseResult.Ok
        ok.snapshot.mangaId shouldBe 5L
        ok.snapshot.chapterId shouldBe 6L
        ok.snapshot.unknownFields.keys shouldBe setOf("brandNew")
    }

    @Test
    fun `blank is empty and garbage is corrupt, neither throws`() {
        ReaderSessionSnapshotCodec.decode(null) shouldBe ReaderSessionSnapshotCodec.ParseResult.Empty
        ReaderSessionSnapshotCodec.decode("  ") shouldBe ReaderSessionSnapshotCodec.ParseResult.Empty
        ReaderSessionSnapshotCodec.decode("{not json") shouldBe ReaderSessionSnapshotCodec.ParseResult.Corrupt
    }

    @Test
    fun `store writes atomically and loads back the same snapshot`(@TempDir dir: File) {
        val store = ReaderSessionSnapshotStore(File(dir, ReaderSessionSnapshotStore.FILE_NAME))

        store.load() shouldBe null
        store.save(full)
        store.load() shouldBe full

        val updated = store.update { it.copy(pageIndex = 18, cleanExit = true) }
        updated?.pageIndex shouldBe 18
        store.load()?.cleanExit shouldBe true

        // No temp files are left behind by the temp+rename write.
        dir.listFiles().orEmpty().map { it.name } shouldBe listOf(ReaderSessionSnapshotStore.FILE_NAME)
    }

    @Test
    fun `posture buckets classify the known window shapes`() {
        ReaderPostureBucket.fromWindowSize(0, 0) shouldBe ReaderPostureBucket.UNKNOWN
        // Razr cover screen: tall and narrow (1080x2520 px aspect).
        ReaderPostureBucket.fromWindowSize(412, 960) shouldBe ReaderPostureBucket.COVER_NARROW
        // TCL Tab landscape: large smallest dimension.
        ReaderPostureBucket.fromWindowSize(1600, 1000) shouldBe ReaderPostureBucket.TABLET_WIDE
        // Standard phone portrait.
        ReaderPostureBucket.fromWindowSize(400, 850) shouldBe ReaderPostureBucket.PHONE_STANDARD
    }
}
