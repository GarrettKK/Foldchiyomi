package eu.kanade.tachiyomi.ui.reader.upscale

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.platform.Fp16Conversions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceBudget
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceTier
import eu.kanade.tachiyomi.util.lang.Hash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

enum class JaNaiUpscaleSkipReason {
    INVALID_DIMENSIONS,
    ALREADY_HIGH_RES,
    EXCEEDS_RAM_BUDGET,
    ANIMATED_IMAGE,
    HDR_OR_GAINMAP,
    UNSUPPORTED_FORMAT,
}

data class JaNaiSourceMetadataHint(
    val width: Int? = null,
    val height: Int? = null,
    val isAnimated: Boolean = false,
    val isHdrOrGainmap: Boolean = false,
    val isBitmapFactorySupported: Boolean = true,
)

sealed interface JaNaiUpscaleOutcome {
    data class Upscaled(
        val bytes: ByteArray,
        val variant: JaNaiModelVariant,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val outputWidth: Int,
        val outputHeight: Int,
        val tileCount: Int,
        val elapsedMs: Long,
        val fromCache: Boolean = false,
        val rgbaPixels: IntArray? = null,
    ) : JaNaiUpscaleOutcome {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Upscaled) return false
            val rgbaEqual = (rgbaPixels == null && other.rgbaPixels == null) ||
                (rgbaPixels != null && other.rgbaPixels != null && rgbaPixels.contentEquals(other.rgbaPixels))
            return bytes.contentEquals(other.bytes) &&
                variant == other.variant &&
                sourceWidth == other.sourceWidth &&
                sourceHeight == other.sourceHeight &&
                outputWidth == other.outputWidth &&
                outputHeight == other.outputHeight &&
                tileCount == other.tileCount &&
                elapsedMs == other.elapsedMs &&
                fromCache == other.fromCache &&
                rgbaEqual
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + variant.hashCode()
            result = 31 * result + sourceWidth
            result = 31 * result + sourceHeight
            result = 31 * result + outputWidth
            result = 31 * result + outputHeight
            result = 31 * result + tileCount
            result = 31 * result + elapsedMs.hashCode()
            result = 31 * result + fromCache.hashCode()
            result = 31 * result + (rgbaPixels?.contentHashCode() ?: 0)
            return result
        }
    }

    data class Skipped(val reason: JaNaiUpscaleSkipReason) : JaNaiUpscaleOutcome
    data class MissingWeights(val variant: JaNaiModelVariant?) : JaNaiUpscaleOutcome
    data object Cancelled : JaNaiUpscaleOutcome
    data class Failed(
        val cause: Throwable?,
        val isOutOfMemory: Boolean = cause is OutOfMemoryError,
    ) : JaNaiUpscaleOutcome
}

data class JaNaiUpscaleStreamResult(
    val stream: InputStream,
    val outcome: JaNaiUpscaleOutcome,
)

internal data class JaNaiImageBounds(
    val width: Int,
    val height: Int,
)

internal data class JaNaiDecodedRgba(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
)

internal interface JaNaiModelLookup {
    fun hasAnyInstalledModel(): Boolean
    fun isModelInstalled(variant: JaNaiModelVariant): Boolean
    fun modelFileFor(variant: JaNaiModelVariant): File
}

internal interface JaNaiBitmapCodec {
    fun decodeBounds(rawBytes: ByteArray): JaNaiImageBounds?
    fun decodeRgba(rawBytes: ByteArray): JaNaiDecodedRgba?
    fun encodePng(pixels: IntArray, width: Int, height: Int): ByteArray
}

internal data class JaNaiTensorMeta(
    val name: String,
    val type: OnnxJavaType,
)

internal sealed interface JaNaiOutputTensorData {
    val shape: LongArray?

    data class Float16(
        val buffer: ShortBuffer,
        override val shape: LongArray?,
    ) : JaNaiOutputTensorData

    data class Float32(
        val buffer: FloatBuffer,
        override val shape: LongArray?,
    ) : JaNaiOutputTensorData
}

internal interface JaNaiOrtRunOptions : AutoCloseable {
    fun setTerminate(terminate: Boolean)
}

internal interface JaNaiOrtSessionHandle : AutoCloseable {
    val inputMeta: JaNaiTensorMeta
    val outputMeta: JaNaiTensorMeta

    fun runFloat16(
        inputName: String,
        inputBuffer: ShortBuffer,
        shape: LongArray,
        runOptions: JaNaiOrtRunOptions,
        consumer: (JaNaiOutputTensorData) -> Unit,
    )

    fun runFloat32(
        inputName: String,
        inputBuffer: FloatBuffer,
        shape: LongArray,
        runOptions: JaNaiOrtRunOptions,
        consumer: (JaNaiOutputTensorData) -> Unit,
    )
}

internal interface JaNaiOrtRuntime {
    fun createSession(
        modelFile: File,
        variant: JaNaiModelVariant,
        budget: DevicePerformanceBudget,
    ): JaNaiOrtSessionHandle

    fun createRunOptions(): JaNaiOrtRunOptions
}

internal object JaNaiImageFormatGuard {

    private const val MAX_HEADER_SCAN_BYTES = 256 * 1024
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )
    private val JXL_ISOBMFF_SIGNATURE = byteArrayOf(
        0x00,
        0x00,
        0x00,
        0x0C,
        0x4A,
        0x58,
        0x4C,
        0x20,
        0x0D,
        0x0A,
        0x87.toByte(),
        0x0A,
    )
    private val HDR_MARKERS = listOf(
        "hdrgm:".encodeToByteArray(),
        "http://ns.adobe.com/hdr-gain-map/".encodeToByteArray(),
        "GainMap".encodeToByteArray(),
        "urn:iso:std:iso:ts:21496".encodeToByteArray(),
    )
    private val ISOBMFF_CONTAINER_BOXES = setOf(
        "meta",
        "iprp",
        "ipco",
        "iref",
        "moov",
        "trak",
        "mdia",
        "minf",
        "stbl",
        "dinf",
    )

    fun inspect(rawBytes: ByteArray): JaNaiUpscaleSkipReason? {
        if (rawBytes.isEmpty()) return JaNaiUpscaleSkipReason.INVALID_DIMENSIONS

        if (isGif(rawBytes)) return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
        if (isJxl(rawBytes)) return JaNaiUpscaleSkipReason.UNSUPPORTED_FORMAT
        if (isPng(rawBytes)) return inspectPng(rawBytes)
        if (isWebp(rawBytes)) return inspectWebp(rawBytes)
        if (isJpeg(rawBytes)) return inspectJpeg(rawBytes)
        if (isIsobmff(rawBytes)) return inspectIsobmff(rawBytes)

        return null
    }

    private fun isGif(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        return asciiEquals(bytes, 0, "GIF87a") || asciiEquals(bytes, 0, "GIF89a")
    }

    private fun isJxl(bytes: ByteArray): Boolean {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0x0A.toByte()) {
            return true
        }
        if (bytes.size >= JXL_ISOBMFF_SIGNATURE.size) {
            return JXL_ISOBMFF_SIGNATURE.indices.all { i -> bytes[i] == JXL_ISOBMFF_SIGNATURE[i] }
        }
        return false
    }

    private fun isPng(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_SIGNATURE.size) return false
        return PNG_SIGNATURE.indices.all { i -> bytes[i] == PNG_SIGNATURE[i] }
    }

    private fun inspectPng(bytes: ByteArray): JaNaiUpscaleSkipReason? {
        val scanLimit = minOf(bytes.size, MAX_HEADER_SCAN_BYTES)
        var offset = PNG_SIGNATURE.size
        while (offset + 12 <= scanLimit) {
            val chunkLen = readIntBe(bytes, offset)
            if (chunkLen < 0) break
            val dataStart = offset + 8
            val nextOffsetLong = dataStart.toLong() + chunkLen.toLong() + 4L
            if (nextOffsetLong > bytes.size.toLong()) break
            val dataEnd = minOf(dataStart + chunkLen, scanLimit)

            when {
                asciiEquals(bytes, offset + 4, "acTL") -> return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
                asciiEquals(bytes, offset + 4, "cICP") -> {
                    if (chunkLen >= 2 && dataStart + 1 < bytes.size) {
                        val transfer = bytes[dataStart + 1].toInt() and 0xFF
                        if (transfer == 16 || transfer == 18) {
                            return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                        }
                    }
                }
                asciiEquals(bytes, offset + 4, "iTXt") || asciiEquals(bytes, offset + 4, "tEXt") -> {
                    if (containsHdrMarker(bytes, dataStart, dataEnd)) {
                        return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                    }
                }
                asciiEquals(bytes, offset + 4, "IDAT") || asciiEquals(bytes, offset + 4, "IEND") -> {
                    return null
                }
            }

            if (nextOffsetLong > scanLimit.toLong()) break
            offset = nextOffsetLong.toInt()
        }
        return null
    }

    private fun isWebp(bytes: ByteArray): Boolean {
        return bytes.size >= 12 &&
            asciiEquals(bytes, 0, "RIFF") &&
            asciiEquals(bytes, 8, "WEBP")
    }

    private fun inspectWebp(bytes: ByteArray): JaNaiUpscaleSkipReason? {
        val scanLimit = minOf(bytes.size, MAX_HEADER_SCAN_BYTES)
        var offset = 12
        while (offset + 8 <= scanLimit) {
            val chunkSize = readUInt32Le(bytes, offset + 4)
            if (chunkSize < 0L) break
            val dataStart = offset + 8
            val dataEnd = minOf((dataStart.toLong() + chunkSize).coerceAtMost(scanLimit.toLong()).toInt(), scanLimit)

            when {
                asciiEquals(bytes, offset, "VP8X") -> {
                    if (chunkSize >= 1L && dataStart < bytes.size) {
                        val flags = bytes[dataStart].toInt() and 0xFF
                        if ((flags and 0x02) != 0) {
                            return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
                        }
                    }
                }
                asciiEquals(bytes, offset, "ANIM") || asciiEquals(bytes, offset, "ANMF") -> {
                    return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
                }
                asciiEquals(bytes, offset, "XMP ") -> {
                    if (containsHdrMarker(bytes, dataStart, dataEnd)) {
                        return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                    }
                }
            }

            val paddedSize = chunkSize + (chunkSize and 1L)
            val nextOffsetLong = dataStart.toLong() + paddedSize
            if (nextOffsetLong <= offset.toLong() || nextOffsetLong > scanLimit.toLong()) break
            offset = nextOffsetLong.toInt()
        }
        return null
    }

    private fun isJpeg(bytes: ByteArray): Boolean {
        return bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
    }

    private fun inspectJpeg(bytes: ByteArray): JaNaiUpscaleSkipReason? {
        val scanLimit = minOf(bytes.size, MAX_HEADER_SCAN_BYTES)
        var pos = 2
        while (pos + 1 < scanLimit) {
            while (pos < scanLimit && bytes[pos] == 0xFF.toByte()) {
                pos++
            }
            if (pos >= scanLimit) break
            val marker = bytes[pos++].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) {
                // EOI or SOS (Start of Scan): stop before compressed image entropy
                break
            }
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8) {
                continue
            }
            if (pos + 2 > scanLimit) break
            val segmentLength = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segmentLength < 2) break
            val dataStart = pos + 2
            val nextPos = pos + segmentLength
            if (nextPos > bytes.size) break
            if (marker in 0xE0..0xEF) {
                val boundedEnd = minOf(nextPos, scanLimit)
                if (containsHdrMarker(bytes, dataStart, boundedEnd)) {
                    return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                }
            }
            if (nextPos > scanLimit) break
            pos = nextPos
        }
        return null
    }

    private fun isIsobmff(bytes: ByteArray): Boolean {
        return bytes.size >= 12 && asciiEquals(bytes, 4, "ftyp")
    }

    private fun inspectIsobmff(bytes: ByteArray): JaNaiUpscaleSkipReason? {
        val scanLimit = minOf(bytes.size, MAX_HEADER_SCAN_BYTES)
        return inspectIsobmffRange(bytes, 0, scanLimit, depth = 0)
    }

    private fun inspectIsobmffRange(
        bytes: ByteArray,
        rangeStart: Int,
        rangeEnd: Int,
        depth: Int,
    ): JaNaiUpscaleSkipReason? {
        if (depth > 6) return null
        var offset = rangeStart
        while (offset + 8 <= rangeEnd) {
            val boxSizeLong = readUInt32Be(bytes, offset)
            val headerSize: Int
            val totalBoxSize: Long
            if (boxSizeLong == 1L) {
                if (offset + 16 > rangeEnd) break
                totalBoxSize = readInt64Be(bytes, offset + 8)
                headerSize = 16
            } else if (boxSizeLong == 0L) {
                totalBoxSize = (rangeEnd - offset).toLong()
                headerSize = 8
            } else {
                totalBoxSize = boxSizeLong
                headerSize = 8
            }
            if (totalBoxSize < headerSize.toLong()) break
            val boxEndLong = offset.toLong() + totalBoxSize
            val boxEnd = boxEndLong.coerceAtMost(rangeEnd.toLong()).toInt()
            val payloadStart = offset + headerSize
            if (payloadStart > boxEnd) break

            val boxType = ascii4(bytes, offset + 4)
            when (boxType) {
                "mdat" -> return null
                "ftyp" -> {
                    if (payloadStart + 4 <= boxEnd) {
                        val major = ascii4(bytes, payloadStart)
                        if (major == "avis" || major == "msf1") {
                            return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
                        }
                    }
                    var compat = payloadStart + 8
                    while (compat + 4 <= boxEnd) {
                        val brand = ascii4(bytes, compat)
                        if (brand == "avis" || brand == "msf1") {
                            return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
                        }
                        compat += 4
                    }
                }
                "tmap" -> return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                "colr" -> {
                    if (payloadStart + 11 <= boxEnd && asciiEquals(bytes, payloadStart, "nclx")) {
                        val transfer = ((bytes[payloadStart + 6].toInt() and 0xFF) shl 8) or
                            (bytes[payloadStart + 7].toInt() and 0xFF)
                        if (transfer == 16 || transfer == 18) {
                            return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                        }
                    }
                }
                "XMP ", "uuid", "iinf" -> {
                    if (containsHdrMarker(bytes, payloadStart, boxEnd)) {
                        return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
                    }
                }
            }

            if (boxType in ISOBMFF_CONTAINER_BOXES) {
                val childStart = if (boxType == "meta") payloadStart + 4 else payloadStart
                if (childStart < boxEnd) {
                    val nested = inspectIsobmffRange(bytes, childStart, boxEnd, depth + 1)
                    if (nested != null) return nested
                }
            }

            if (boxEndLong > rangeEnd.toLong() || boxEnd <= offset) break
            offset = boxEnd
        }
        return null
    }

    private fun containsHdrMarker(bytes: ByteArray, start: Int, end: Int): Boolean {
        if (start >= end) return false
        for (marker in HDR_MARKERS) {
            if (indexOfBytes(bytes, start, end, marker) >= 0) {
                return true
            }
        }
        return false
    }

    private fun indexOfBytes(haystack: ByteArray, start: Int, end: Int, needle: ByteArray): Int {
        if (needle.isEmpty() || end - start < needle.size) return -1
        val maxStart = end - needle.size
        var i = start
        while (i <= maxStart) {
            var matched = true
            var j = 0
            while (j < needle.size) {
                if (haystack[i + j] != needle[j]) {
                    matched = false
                    break
                }
                j++
            }
            if (matched) return i
            i++
        }
        return -1
    }

    private fun asciiEquals(bytes: ByteArray, offset: Int, target: String): Boolean {
        if (offset < 0 || offset + target.length > bytes.size) return false
        for (i in target.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != target[i].code) return false
        }
        return true
    }

    private fun ascii4(bytes: ByteArray, offset: Int): String {
        if (offset + 4 > bytes.size) return ""
        return buildString(4) {
            for (i in 0 until 4) {
                append((bytes[offset + i].toInt() and 0xFF).toChar())
            }
        }
    }

    private fun readIntBe(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun readUInt32Be(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
    }

    private fun readUInt32Le(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }

    private fun readInt64Be(bytes: ByteArray, offset: Int): Long {
        var acc = 0L
        for (i in 0 until 8) {
            acc = (acc shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        return acc
    }
}

internal class TileInputWorkspace(initialCapacityBytes: Int) {
    var byteBuffer: ByteBuffer = allocateDirect(initialCapacityBytes.coerceAtLeast(16))
        private set

    fun ensureCapacity(requiredBytes: Int): ByteBuffer {
        if (byteBuffer.capacity() < requiredBytes) {
            byteBuffer = allocateDirect(requiredBytes)
        }
        byteBuffer.clear()
        return byteBuffer
    }

    fun prepareShortBuffer(elementCount: Int): ShortBuffer {
        val requiredBytes = elementCount * 2
        val buf = ensureCapacity(requiredBytes)
        buf.limit(requiredBytes)
        return buf.asShortBuffer().apply {
            position(0)
            limit(elementCount)
        }
    }

    fun prepareFloatBuffer(elementCount: Int): FloatBuffer {
        val requiredBytes = elementCount * 4
        val buf = ensureCapacity(requiredBytes)
        buf.limit(requiredBytes)
        return buf.asFloatBuffer().apply {
            position(0)
            limit(elementCount)
        }
    }

    companion object {
        private fun allocateDirect(capacityBytes: Int): ByteBuffer =
            ByteBuffer.allocateDirect(capacityBytes).order(ByteOrder.nativeOrder())
    }
}

/**
 * Production on-device 2x page upscaler powered by ONNX Runtime Android.
 *
 * Key properties:
 * - Lazy initialization: zero ONNX Runtime, disk cache, or thread setup until upscaling runs.
 * - Pre-decode fast paths: skips animated/HDR/incompatible pages, checks model availability, and
 *   serves `<30ms` [JaNaiUpscaledPageCache] hits before calling `BitmapFactory`.
 * - Dynamic tensor precision inspection (`FLOAT16` via reusable direct [ShortBuffer] +
 *   [Fp16Conversions] vs `FLOAT`), edge-replicated tile padding to multiples of 16, and safe
 *   crop/overlap stitching.
 * - Tier-bounded LRU session pool (`2` on `FLAGSHIP`, `1` on `BALANCED`/`CONSTRAINED`) with
 *   active-run refcounting, cooperative `RunOptions.setTerminate(true)` cancellation, non-blocking
 *   memory trim release, and blocking `clearModels()` release.
 */
@SingleIn(AppScope::class)
class JaNaiPageUpscaler internal constructor(
    private val modelLookup: JaNaiModelLookup,
    private val upscaledPageCache: JaNaiUpscaledPageCache?,
    private val coordinator: JaNaiUpscaleCoordinator?,
    private val bitmapCodec: JaNaiBitmapCodec,
    private val ortRuntime: JaNaiOrtRuntime,
    private val clockNs: () -> Long = System::nanoTime,
) {

    @Inject
    constructor(
        context: Context,
        modelManager: JaNaiModelManager,
        upscaledPageCache: JaNaiUpscaledPageCache,
        coordinator: JaNaiUpscaleCoordinator,
    ) : this(
        modelLookup = ModelManagerLookup(modelManager),
        upscaledPageCache = upscaledPageCache,
        coordinator = coordinator,
        bitmapCodec = AndroidJaNaiBitmapCodec,
        ortRuntime = AndroidJaNaiOrtRuntime(context.applicationInfo?.nativeLibraryDir),
        clockNs = System::nanoTime,
    )

    fun interface JaNaiViewerToken : AutoCloseable {
        override fun close()
    }

    private data class SessionKey(
        val variant: JaNaiModelVariant,
        val modelPath: String,
        val fileLengthBytes: Long,
        val tier: DevicePerformanceTier,
    )

    private class ManagedSession(
        val key: SessionKey,
        val session: JaNaiOrtSessionHandle,
    ) {
        val runLock = Any()
        var activeRuns = 0
        var retired = false
        var closingStarted = false
    }

    private class ActiveRunHandle(
        private val runOptions: JaNaiOrtRunOptions,
        val viewerId: Long?,
    ) : AutoCloseable {
        private val handleLock = Any()

        @Volatile
        var terminated: Boolean = false
            private set

        private var closed: Boolean = false

        fun terminate() {
            synchronized(handleLock) {
                terminated = true
                if (!closed) {
                    runCatching { runOptions.setTerminate(true) }
                }
            }
        }

        fun rawOptions(): JaNaiOrtRunOptions = runOptions

        override fun close() {
            synchronized(handleLock) {
                if (closed) return
                closed = true
                runCatching { runOptions.close() }
            }
        }
    }

    private val sessionLock = ReentrantLock()
    private val sessionDrainedCondition = sessionLock.newCondition()
    private val sessionCache = LinkedHashMap<SessionKey, ManagedSession>(4, 0.75f, true)
    private val inFlightSessions = HashSet<ManagedSession>()
    private var activeViewers = 0
    private var nextViewerId = 1L
    private var sessionEpoch = 0L
    private var pendingSessionCloses = 0

    private val runHandlesLock = Any()
    private val activeRunHandles = HashSet<ActiveRunHandle>()

    private val workspaceLock = Any()
    private var cachedWorkspace: TileInputWorkspace? = null
    private var workspaceEpoch = 0L

    private val asyncCacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val pendingCacheJobs = Collections.synchronizedSet(HashSet<Job>())

    internal suspend fun awaitPendingCacheWritesForTest() {
        while (true) {
            val snapshot = synchronized(pendingCacheJobs) { pendingCacheJobs.toList() }
            if (snapshot.isEmpty()) return
            snapshot.forEach { it.join() }
        }
    }

    init {
        coordinator?.bindUpscaler(
            onRelease = { release(waitForActiveRuns = true) },
            onTrim = { _ -> release(waitForActiveRuns = false) },
        )
    }

    fun acquireViewer(): JaNaiViewerToken {
        val viewerId = sessionLock.withLock {
            val id = nextViewerId++
            activeViewers++
            id
        }
        val closed = AtomicBoolean(false)
        return IdentifiedViewerToken(
            viewerId = viewerId,
            delegate = JaNaiViewerToken {
                if (!closed.compareAndSet(false, true)) return@JaNaiViewerToken
                terminateRunsForViewer(viewerId)
                val toClose = sessionLock.withLock {
                    activeViewers = (activeViewers - 1).coerceAtLeast(0)
                    if (activeViewers == 0) {
                        retireAllCachedSessionsLocked()
                    } else {
                        emptyList()
                    }
                }
                closeRetiredIdleSessions(toClose)
            },
        )
    }

    fun maybeUpscaleBytes(
        pageIdentity: JaNaiPageIdentity?,
        rawBytes: ByteArray,
        budget: DevicePerformanceBudget,
        sourceHint: JaNaiSourceMetadataHint? = null,
        viewerToken: JaNaiViewerToken? = null,
        skipSynchronousPngEncode: Boolean = false,
        isCancelled: () -> Boolean = { false },
    ): JaNaiUpscaleOutcome {
        val startNs = clockNs()
        if (rawBytes.isEmpty()) {
            return JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.INVALID_DIMENSIONS)
        }
        if (isCancelled()) {
            return JaNaiUpscaleOutcome.Cancelled
        }

        // 1. Metadata & pure-JVM format guard BEFORE BitmapFactory and missing-weights checks.
        checkPreDecodeHintAndFormat(rawBytes, budget, sourceHint)?.let { skipReason ->
            return JaNaiUpscaleOutcome.Skipped(skipReason)
        }

        // 2. Fast missing-weights check BEFORE BitmapFactory allocation.
        if (!modelLookup.hasAnyInstalledModel()) {
            return JaNaiUpscaleOutcome.MissingWeights(variant = null)
        }
        if (isCancelled()) {
            return JaNaiUpscaleOutcome.Cancelled
        }

        val contentSha256 = if (pageIdentity != null && upscaledPageCache != null) {
            Hash.sha256(rawBytes)
        } else {
            null
        }

        // 3. Pre-decode disk cache check BEFORE BitmapFactory and ONNX Runtime.
        if (pageIdentity != null && contentSha256 != null && upscaledPageCache != null) {
            val cached = upscaledPageCache.findPreDecodeMatch(
                identity = pageIdentity,
                contentSha256 = contentSha256,
                policyVersion = JaNaiUpscalePolicy.POLICY_VERSION,
            )
            if (cached != null && isCachedEntryConfirmed(cached, budget)) {
                if (isCancelled()) return JaNaiUpscaleOutcome.Cancelled
                val elapsedMs = ((clockNs() - startNs) / NANOS_PER_MILLI).coerceAtLeast(0L)
                val outW = if (cached.sourceWidth > 0) cached.sourceWidth * JaNaiUpscalePolicy.SCALE_FACTOR else -1
                val outH = if (cached.sourceHeight > 0) cached.sourceHeight * JaNaiUpscalePolicy.SCALE_FACTOR else -1
                return JaNaiUpscaleOutcome.Upscaled(
                    bytes = cached.encodedBytes,
                    variant = cached.variant,
                    sourceWidth = cached.sourceWidth,
                    sourceHeight = cached.sourceHeight,
                    outputWidth = outW,
                    outputHeight = outH,
                    tileCount = 0,
                    elapsedMs = elapsedMs,
                    fromCache = true,
                )
            }
        }

        if (isCancelled()) return JaNaiUpscaleOutcome.Cancelled

        // Setup (decode + run-options allocation) lives inside the same failure
        // boundary as the tiled run: a setup failure returns Failed so the reader
        // falls back to the original page instead of surfacing an error page.
        var runHandle: ActiveRunHandle? = null
        return try {
            // 4. Bounds-only pre-check BEFORE allocating full ARGB_8888 Bitmap (reuses caller hint when already inspected).
            val hintedWidth = sourceHint?.width?.takeIf { it > 0 }
            val hintedHeight = sourceHint?.height?.takeIf { it > 0 }
            val bounds = if (hintedWidth != null && hintedHeight != null) {
                JaNaiImageBounds(width = hintedWidth, height = hintedHeight)
            } else {
                bitmapCodec.decodeBounds(rawBytes)
                    ?: return JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.INVALID_DIMENSIONS)
            }
            checkDimensionLimits(bounds.width, bounds.height, budget)?.let { skipReason ->
                return JaNaiUpscaleOutcome.Skipped(skipReason)
            }
            if (isCancelled()) return JaNaiUpscaleOutcome.Cancelled

            // 5. Full pixel decode (Bitmap is recycled immediately inside bitmapCodec.decodeRgba).
            val decoded = bitmapCodec.decodeRgba(rawBytes)
                ?: return JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.INVALID_DIMENSIONS)
            checkDimensionLimits(decoded.width, decoded.height, budget)?.let { skipReason ->
                return JaNaiUpscaleOutcome.Skipped(skipReason)
            }
            if (isCancelled()) return JaNaiUpscaleOutcome.Cancelled

            val isGrayscale = JaNaiUpscalePolicy.isGrayscaleArgb(decoded.pixels, decoded.width, decoded.height)
            val decision = when (
                val policy = JaNaiUpscalePolicy.evaluatePage(
                    width = decoded.width,
                    height = decoded.height,
                    isGrayscale = isGrayscale,
                    budget = budget,
                )
            ) {
                is JaNaiUpscaleDecision.Skip -> {
                    return JaNaiUpscaleOutcome.Skipped(policy.reason.toUpscaleSkipReason())
                }
                is JaNaiUpscaleDecision.Upscale -> policy
            }

            // 6. Per-variant weights check BEFORE ORT session creation.
            if (!modelLookup.isModelInstalled(decision.variant)) {
                return JaNaiUpscaleOutcome.MissingWeights(decision.variant)
            }
            val modelFile = modelLookup.modelFileFor(decision.variant)
            if (!modelFile.isFile || modelFile.length() <= 0L) {
                return JaNaiUpscaleOutcome.MissingWeights(decision.variant)
            }
            if (isCancelled()) return JaNaiUpscaleOutcome.Cancelled

            val viewerId = (viewerToken as? IdentifiedViewerToken)?.viewerId
            val activeRunHandle = ActiveRunHandle(ortRuntime.createRunOptions(), viewerId)
            runHandle = activeRunHandle
            registerActiveRun(activeRunHandle)

            val outPixels = upscaleTiled(
                modelFile = modelFile,
                variant = decision.variant,
                budget = budget,
                srcPixels = decoded.pixels,
                width = decoded.width,
                height = decoded.height,
                tileSize = decision.tileSize,
                overlap = decision.overlapPx,
                runHandle = activeRunHandle,
                isCancelled = isCancelled,
            ) ?: return JaNaiUpscaleOutcome.Cancelled

            if (isCancelled() || activeRunHandle.terminated) {
                return JaNaiUpscaleOutcome.Cancelled
            }

            val outWidth = decoded.width * JaNaiUpscalePolicy.SCALE_FACTOR
            val outHeight = decoded.height * JaNaiUpscalePolicy.SCALE_FACTOR
            if (skipSynchronousPngEncode) {
                if (pageIdentity != null && contentSha256 != null && upscaledPageCache != null) {
                    val cacheKey = JaNaiPageCacheKey(
                        sourceId = pageIdentity.sourceId,
                        mangaId = pageIdentity.mangaId,
                        chapterKey = pageIdentity.chapterKey,
                        pageIndex = pageIdentity.pageIndex,
                        contentSha256 = contentSha256,
                        variant = decision.variant,
                        policyVersion = JaNaiUpscalePolicy.POLICY_VERSION,
                    )
                    val job = asyncCacheScope.launch {
                        if (isCancelled()) return@launch
                        try {
                            val pngBytes = bitmapCodec.encodePng(outPixels, outWidth, outHeight)
                            if (!isCancelled()) {
                                upscaledPageCache.putWithMetadata(
                                    key = cacheKey,
                                    encodedBytes = pngBytes,
                                    sourceWidth = decoded.width,
                                    sourceHeight = decoded.height,
                                    isGrayscale = isGrayscale,
                                )
                            }
                        } catch (_: OutOfMemoryError) {
                            // Best-effort disk cache write; viewer already holds direct RGBA pixels.
                        } catch (t: Throwable) {
                            if (t !is CancellationException) {
                                logcat(LogPriority.WARN, t) { "Async JaNai cache encode failed" }
                            }
                        }
                    }
                    pendingCacheJobs.add(job)
                    job.invokeOnCompletion { pendingCacheJobs.remove(job) }
                }

                val elapsedMs = ((clockNs() - startNs) / NANOS_PER_MILLI).coerceAtLeast(0L)
                logcat(LogPriority.INFO) {
                    "JaNai 2x ${decision.variant.name} ${decoded.width}x${decoded.height} -> " +
                        "${outWidth}x$outHeight (${decision.tileCount} tiles @ ${decision.tileSize}px, direct RGBA) in ${elapsedMs}ms"
                }

                return JaNaiUpscaleOutcome.Upscaled(
                    bytes = ByteArray(0),
                    variant = decision.variant,
                    sourceWidth = decoded.width,
                    sourceHeight = decoded.height,
                    outputWidth = outWidth,
                    outputHeight = outHeight,
                    tileCount = decision.tileCount,
                    elapsedMs = elapsedMs,
                    fromCache = false,
                    rgbaPixels = outPixels,
                )
            }

            val encodedBytes = bitmapCodec.encodePng(outPixels, outWidth, outHeight)

            if (isCancelled() || activeRunHandle.terminated) {
                return JaNaiUpscaleOutcome.Cancelled
            }

            if (pageIdentity != null && contentSha256 != null && upscaledPageCache != null) {
                val cacheKey = JaNaiPageCacheKey(
                    sourceId = pageIdentity.sourceId,
                    mangaId = pageIdentity.mangaId,
                    chapterKey = pageIdentity.chapterKey,
                    pageIndex = pageIdentity.pageIndex,
                    contentSha256 = contentSha256,
                    variant = decision.variant,
                    policyVersion = JaNaiUpscalePolicy.POLICY_VERSION,
                )
                upscaledPageCache.putWithMetadata(
                    key = cacheKey,
                    encodedBytes = encodedBytes,
                    sourceWidth = decoded.width,
                    sourceHeight = decoded.height,
                    isGrayscale = isGrayscale,
                )
            }

            val elapsedMs = ((clockNs() - startNs) / NANOS_PER_MILLI).coerceAtLeast(0L)
            logcat(LogPriority.INFO) {
                "JaNai 2x ${decision.variant.name} ${decoded.width}x${decoded.height} -> " +
                    "${outWidth}x$outHeight (${decision.tileCount} tiles @ ${decision.tileSize}px) in ${elapsedMs}ms"
            }

            JaNaiUpscaleOutcome.Upscaled(
                bytes = encodedBytes,
                variant = decision.variant,
                sourceWidth = decoded.width,
                sourceHeight = decoded.height,
                outputWidth = outWidth,
                outputHeight = outHeight,
                tileCount = decision.tileCount,
                elapsedMs = elapsedMs,
                fromCache = false,
            )
        } catch (_: CancellationException) {
            JaNaiUpscaleOutcome.Cancelled
        } catch (oom: OutOfMemoryError) {
            logcat(LogPriority.WARN, oom) { "JaNai upscale ran out of memory; releasing sessions" }
            release(waitForActiveRuns = false)
            JaNaiUpscaleOutcome.Failed(cause = oom, isOutOfMemory = true)
        } catch (t: Throwable) {
            if (isCancelled() || runHandle?.terminated == true) {
                JaNaiUpscaleOutcome.Cancelled
            } else {
                logcat(LogPriority.WARN, t) { "JaNai upscale failed; falling back to original page" }
                JaNaiUpscaleOutcome.Failed(cause = t, isOutOfMemory = false)
            }
        } finally {
            runHandle?.let {
                unregisterActiveRun(it)
                it.close()
            }
        }
    }

    fun maybeUpscaleStream(
        pageIdentity: JaNaiPageIdentity? = null,
        input: InputStream,
        budget: DevicePerformanceBudget,
        sourceHint: JaNaiSourceMetadataHint? = null,
        viewerToken: JaNaiViewerToken? = null,
        isCancelled: () -> Boolean = { false },
    ): JaNaiUpscaleStreamResult {
        val rawBytes = input.readBytes()
        val outcome = maybeUpscaleBytes(
            pageIdentity = pageIdentity,
            rawBytes = rawBytes,
            budget = budget,
            sourceHint = sourceHint,
            viewerToken = viewerToken,
            isCancelled = isCancelled,
        )
        val stream = when (outcome) {
            is JaNaiUpscaleOutcome.Upscaled -> ByteArrayInputStream(outcome.bytes)
            else -> ByteArrayInputStream(rawBytes)
        }
        return JaNaiUpscaleStreamResult(stream = stream, outcome = outcome)
    }

    /**
     * Releases cached ONNX Runtime sessions and tile workspaces safely.
     *
     * When [waitForActiveRuns] is `false` (for Main-thread memory trim or viewer close),
     * returns immediately without blocking and lets any in-flight worker close its retired
     * session upon completion. When `true` (for model deletion in `clearModels()`), waits
     * up to [ACTIVE_RUN_DRAIN_TIMEOUT_MS] for active runs and session closes to complete.
     */
    fun release(waitForActiveRuns: Boolean = false) {
        terminateAllActiveRuns()

        synchronized(workspaceLock) {
            cachedWorkspace = null
            workspaceEpoch++
        }

        val toCloseNow = sessionLock.withLock {
            sessionEpoch++
            retireAllCachedSessionsLocked()
        }
        closeRetiredIdleSessions(toCloseNow)

        if (waitForActiveRuns) {
            waitForSessionDrain(ACTIVE_RUN_DRAIN_TIMEOUT_MS)
        }
    }

    private fun checkPreDecodeHintAndFormat(
        rawBytes: ByteArray,
        budget: DevicePerformanceBudget,
        sourceHint: JaNaiSourceMetadataHint?,
    ): JaNaiUpscaleSkipReason? {
        if (sourceHint != null) {
            if (sourceHint.isAnimated) return JaNaiUpscaleSkipReason.ANIMATED_IMAGE
            if (sourceHint.isHdrOrGainmap) return JaNaiUpscaleSkipReason.HDR_OR_GAINMAP
            if (!sourceHint.isBitmapFactorySupported) return JaNaiUpscaleSkipReason.UNSUPPORTED_FORMAT
            if (sourceHint.width != null && sourceHint.height != null) {
                checkDimensionLimits(sourceHint.width, sourceHint.height, budget)?.let { return it }
            }
        }
        return JaNaiImageFormatGuard.inspect(rawBytes)
    }

    private fun checkDimensionLimits(
        width: Int,
        height: Int,
        budget: DevicePerformanceBudget,
    ): JaNaiUpscaleSkipReason? {
        if (width <= 0 || height <= 0) return JaNaiUpscaleSkipReason.INVALID_DIMENSIONS
        val pixels = width.toLong() * height.toLong()
        if (width >= JaNaiUpscalePolicy.MAX_SOURCE_WIDTH_PX || pixels >= JaNaiUpscalePolicy.MAX_SOURCE_PIXELS) {
            return JaNaiUpscaleSkipReason.ALREADY_HIGH_RES
        }
        val outputPixels = pixels * JaNaiUpscalePolicy.SCALE_FACTOR * JaNaiUpscalePolicy.SCALE_FACTOR
        if (budget.tier == DevicePerformanceTier.CONSTRAINED &&
            outputPixels > JaNaiUpscalePolicy.CONSTRAINED_MAX_OUTPUT_PIXELS
        ) {
            return JaNaiUpscaleSkipReason.EXCEEDS_RAM_BUDGET
        }
        return null
    }

    private fun isCachedEntryConfirmed(
        cached: JaNaiCachedPage,
        budget: DevicePerformanceBudget,
    ): Boolean {
        if (cached.policyVersion != JaNaiUpscalePolicy.POLICY_VERSION) return false
        if (!modelLookup.isModelInstalled(cached.variant)) return false
        if (cached.sourceWidth > 0 && cached.sourceHeight > 0) {
            if (checkDimensionLimits(cached.sourceWidth, cached.sourceHeight, budget) != null) {
                return false
            }
            if (cached.isGrayscale != null) {
                val decision = JaNaiUpscalePolicy.evaluatePage(
                    width = cached.sourceWidth,
                    height = cached.sourceHeight,
                    isGrayscale = cached.isGrayscale,
                    budget = budget,
                )
                if (decision !is JaNaiUpscaleDecision.Upscale || decision.variant != cached.variant) {
                    return false
                }
            }
        }
        return true
    }

    private fun upscaleTiled(
        modelFile: File,
        variant: JaNaiModelVariant,
        budget: DevicePerformanceBudget,
        srcPixels: IntArray,
        width: Int,
        height: Int,
        tileSize: Int,
        overlap: Int,
        runHandle: ActiveRunHandle,
        isCancelled: () -> Boolean,
    ): IntArray? {
        val scale = JaNaiUpscalePolicy.SCALE_FACTOR
        val outWidth = width * scale
        val outHeight = height * scale
        val outPixels = IntArray(outWidth * outHeight)
        val step = (tileSize - overlap * 2).coerceAtLeast(64)

        val managed = acquireSession(modelFile, variant, budget)
        var borrowEpoch = 0L
        var borrowedWorkspace: TileInputWorkspace? = null
        try {
            val (epoch, workspace) = borrowWorkspace(
                initialCapacityBytes = 3 * padToMultipleOf16(min(tileSize, width)) *
                    padToMultipleOf16(min(tileSize, height)) * 4,
            )
            borrowEpoch = epoch
            borrowedWorkspace = workspace
            val inputMeta = managed.session.inputMeta
            val outputMeta = managed.session.outputMeta
            if (inputMeta.type != OnnxJavaType.FLOAT16 && inputMeta.type != OnnxJavaType.FLOAT) {
                throw IllegalStateException("Unsupported ONNX input tensor type: ${inputMeta.type}")
            }
            if (outputMeta.type != OnnxJavaType.FLOAT16 && outputMeta.type != OnnxJavaType.FLOAT) {
                throw IllegalStateException("Unsupported ONNX output tensor type: ${outputMeta.type}")
            }

            var y = 0
            while (y < height) {
                val tileTop = (y - overlap).coerceAtLeast(0)
                val tileBottom = min(y + step + overlap, height)
                val tileH = tileBottom - tileTop
                val paddedH = padToMultipleOf16(tileH)

                var x = 0
                while (x < width) {
                    if (isCancelled() || runHandle.terminated) {
                        runHandle.terminate()
                        return null
                    }

                    val tileLeft = (x - overlap).coerceAtLeast(0)
                    val tileRight = min(x + step + overlap, width)
                    val tileW = tileRight - tileLeft
                    val paddedW = padToMultipleOf16(tileW)

                    val planeSize = paddedW * paddedH
                    val elemCount = 3 * planeSize
                    val shape = longArrayOf(1L, 3L, paddedH.toLong(), paddedW.toLong())

                    val validLeft = (x - tileLeft) * scale
                    val validTop = (y - tileTop) * scale
                    val validRight = (min(x + step, width) - tileLeft) * scale
                    val validBottom = (min(y + step, height) - tileTop) * scale

                    var cancelledInsideRun = false
                    synchronized(managed.runLock) {
                        if (isCancelled() || runHandle.terminated) {
                            runHandle.terminate()
                            return null
                        }
                        val consumeOutput: (JaNaiOutputTensorData) -> Unit = { outTensorData ->
                            if (isCancelled() || runHandle.terminated) {
                                runHandle.terminate()
                                cancelledInsideRun = true
                            } else {
                                val outShape = outTensorData.shape
                                val outTensorH = if (outShape != null && outShape.size >= 4 && outShape[2] > 0L) {
                                    outShape[2].toInt()
                                } else {
                                    paddedH * scale
                                }
                                val outTensorW = if (outShape != null && outShape.size >= 4 && outShape[3] > 0L) {
                                    outShape[3].toInt()
                                } else {
                                    paddedW * scale
                                }
                                require(outTensorW >= validRight && outTensorH >= validBottom) {
                                    "ONNX output shape ${outTensorW}x$outTensorH smaller than crop ${validRight}x$validBottom"
                                }
                                stitchTileOutput(
                                    output = outTensorData,
                                    outTensorW = outTensorW,
                                    outTensorH = outTensorH,
                                    tileLeft = tileLeft,
                                    tileTop = tileTop,
                                    validLeft = validLeft,
                                    validTop = validTop,
                                    validRight = validRight,
                                    validBottom = validBottom,
                                    scale = scale,
                                    outPixels = outPixels,
                                    outWidth = outWidth,
                                )
                            }
                        }
                        if (inputMeta.type == OnnxJavaType.FLOAT16) {
                            val shortBuf = workspace.prepareShortBuffer(elemCount)
                            fillTileFloat16(
                                srcPixels = srcPixels,
                                srcWidth = width,
                                tileLeft = tileLeft,
                                tileTop = tileTop,
                                tileW = tileW,
                                tileH = tileH,
                                paddedW = paddedW,
                                paddedH = paddedH,
                                dst = shortBuf,
                            )
                            managed.session.runFloat16(
                                inputName = inputMeta.name,
                                inputBuffer = shortBuf,
                                shape = shape,
                                runOptions = runHandle.rawOptions(),
                                consumer = consumeOutput,
                            )
                        } else {
                            val floatBuf = workspace.prepareFloatBuffer(elemCount)
                            fillTileFloat32(
                                srcPixels = srcPixels,
                                srcWidth = width,
                                tileLeft = tileLeft,
                                tileTop = tileTop,
                                tileW = tileW,
                                tileH = tileH,
                                paddedW = paddedW,
                                paddedH = paddedH,
                                dst = floatBuf,
                            )
                            managed.session.runFloat32(
                                inputName = inputMeta.name,
                                inputBuffer = floatBuf,
                                shape = shape,
                                runOptions = runHandle.rawOptions(),
                                consumer = consumeOutput,
                            )
                        }
                    }

                    if (cancelledInsideRun || isCancelled() || runHandle.terminated) {
                        runHandle.terminate()
                        return null
                    }

                    x += step
                }
                y += step
            }

            return outPixels
        } finally {
            borrowedWorkspace?.let { returnWorkspace(borrowEpoch, it) }
            releaseManagedSession(managed)
        }
    }

    private fun acquireSession(
        modelFile: File,
        variant: JaNaiModelVariant,
        budget: DevicePerformanceBudget,
    ): ManagedSession {
        val key = SessionKey(
            variant = variant,
            modelPath = modelFile.absolutePath,
            fileLengthBytes = modelFile.length(),
            tier = budget.tier,
        )
        val maxSessions = maxSessionsForTier(budget.tier)
        val (cached, preEvicted, createEpoch) = sessionLock.withLock {
            val existing = sessionCache[key]
            if (existing != null && !existing.retired) {
                existing.activeRuns++
                Triple(existing, emptyList(), sessionEpoch)
            } else {
                val evicted = trimCacheForInsertLocked(maxEntriesAfterInsert = maxSessions - 1)
                Triple(null, evicted, sessionEpoch)
            }
        }

        closeRetiredIdleSessions(preEvicted)
        if (cached != null) return cached

        val createdHandle = ortRuntime.createSession(modelFile, variant, budget)
        val created = ManagedSession(key, createdHandle)

        var redundantToClose: JaNaiOrtSessionHandle? = null
        var overflowToClose: List<ManagedSession> = emptyList()
        val chosen = sessionLock.withLock {
            val existing = sessionCache[key]
            if (existing != null && !existing.retired) {
                existing.activeRuns++
                redundantToClose = createdHandle
                existing
            } else {
                created.activeRuns = 1
                if (sessionEpoch != createEpoch) {
                    // release() ran while createSession() was loading; run once as retired so finally closes it.
                    created.retired = true
                    inFlightSessions.add(created)
                } else {
                    overflowToClose = trimCacheForInsertLocked(maxEntriesAfterInsert = maxSessions - 1)
                    sessionCache[key] = created
                }
                created
            }
        }

        if (redundantToClose != null) {
            runCatching { redundantToClose.close() }
        }
        closeRetiredIdleSessions(overflowToClose)
        return chosen
    }

    private fun releaseManagedSession(managed: ManagedSession) {
        val closeNow = sessionLock.withLock {
            managed.activeRuns = (managed.activeRuns - 1).coerceAtLeast(0)
            val shouldClose = managed.retired && managed.activeRuns == 0 && !managed.closingStarted
            if (shouldClose) {
                managed.closingStarted = true
                pendingSessionCloses++
            } else if (managed.activeRuns == 0) {
                sessionDrainedCondition.signalAll()
            }
            shouldClose
        }
        if (closeNow) {
            try {
                runCatching { managed.session.close() }
            } finally {
                sessionLock.withLock {
                    inFlightSessions.remove(managed)
                    pendingSessionCloses = (pendingSessionCloses - 1).coerceAtLeast(0)
                    sessionDrainedCondition.signalAll()
                }
            }
        }
    }

    private fun trimCacheForInsertLocked(maxEntriesAfterInsert: Int): List<ManagedSession> {
        val targetMax = maxEntriesAfterInsert.coerceAtLeast(0)
        val idleToClose = ArrayList<ManagedSession>()
        val iterator = sessionCache.entries.iterator()
        while (sessionCache.size > targetMax && iterator.hasNext()) {
            val eldest = iterator.next().value
            iterator.remove()
            eldest.retired = true
            if (eldest.activeRuns == 0 && !eldest.closingStarted) {
                eldest.closingStarted = true
                pendingSessionCloses++
                idleToClose.add(eldest)
            } else if (eldest.activeRuns > 0) {
                inFlightSessions.add(eldest)
            }
        }
        return idleToClose
    }

    private fun retireAllCachedSessionsLocked(): List<ManagedSession> {
        if (sessionCache.isEmpty()) return emptyList()
        val idleToClose = ArrayList<ManagedSession>(sessionCache.size)
        for (managed in sessionCache.values) {
            managed.retired = true
            if (managed.activeRuns == 0 && !managed.closingStarted) {
                managed.closingStarted = true
                pendingSessionCloses++
                idleToClose.add(managed)
            } else if (managed.activeRuns > 0) {
                inFlightSessions.add(managed)
            }
        }
        sessionCache.clear()
        return idleToClose
    }

    private fun closeRetiredIdleSessions(sessions: List<ManagedSession>) {
        if (sessions.isEmpty()) return
        for (managed in sessions) {
            try {
                runCatching { managed.session.close() }
            } finally {
                sessionLock.withLock {
                    inFlightSessions.remove(managed)
                    pendingSessionCloses = (pendingSessionCloses - 1).coerceAtLeast(0)
                    sessionDrainedCondition.signalAll()
                }
            }
        }
    }

    private fun waitForSessionDrain(timeoutMs: Long) {
        val deadlineNs = System.nanoTime() + timeoutMs * NANOS_PER_MILLI
        sessionLock.withLock {
            while (pendingSessionCloses > 0 || inFlightSessions.any { it.activeRuns > 0 }) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) break
                try {
                    sessionDrainedCondition.await(remainingNs, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }

    private fun borrowWorkspace(initialCapacityBytes: Int): Pair<Long, TileInputWorkspace> {
        synchronized(workspaceLock) {
            val existing = cachedWorkspace
            cachedWorkspace = null
            val ws = existing ?: TileInputWorkspace(initialCapacityBytes)
            return workspaceEpoch to ws
        }
    }

    private fun returnWorkspace(borrowEpoch: Long, workspace: TileInputWorkspace) {
        synchronized(workspaceLock) {
            if (workspaceEpoch == borrowEpoch) {
                val current = cachedWorkspace
                if (current == null || workspace.byteBuffer.capacity() >= current.byteBuffer.capacity()) {
                    cachedWorkspace = workspace
                }
            }
        }
    }

    private fun registerActiveRun(handle: ActiveRunHandle) {
        synchronized(runHandlesLock) {
            activeRunHandles.add(handle)
        }
    }

    private fun unregisterActiveRun(handle: ActiveRunHandle) {
        synchronized(runHandlesLock) {
            activeRunHandles.remove(handle)
        }
    }

    private fun terminateRunsForViewer(viewerId: Long) {
        val matching = synchronized(runHandlesLock) {
            activeRunHandles.filter { it.viewerId == viewerId }
        }
        matching.forEach { it.terminate() }
    }

    private fun terminateAllActiveRuns() {
        val snapshot = synchronized(runHandlesLock) {
            activeRunHandles.toList()
        }
        snapshot.forEach { it.terminate() }
    }

    /** Internal helper preserving viewer ID tracking across [acquireViewer]. */
    private class IdentifiedViewerToken(
        val viewerId: Long,
        private val delegate: JaNaiViewerToken,
    ) : JaNaiViewerToken by delegate

    private class ModelManagerLookup(
        private val modelManager: JaNaiModelManager,
    ) : JaNaiModelLookup {
        override fun hasAnyInstalledModel(): Boolean = modelManager.hasAnyInstalledModel()
        override fun isModelInstalled(variant: JaNaiModelVariant): Boolean = modelManager.isModelInstalled(variant)
        override fun modelFileFor(variant: JaNaiModelVariant): File = modelManager.modelFileFor(variant)
    }

    companion object {
        const val TILE_PAD_MULTIPLE = 16
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val ACTIVE_RUN_DRAIN_TIMEOUT_MS = 2_000L

        internal fun maxSessionsForTier(tier: DevicePerformanceTier): Int =
            if (tier == DevicePerformanceTier.FLAGSHIP) 2 else 1

        internal fun padToMultipleOf16(dimension: Int): Int {
            val safe = dimension.coerceAtLeast(1)
            return ((safe + TILE_PAD_MULTIPLE - 1) / TILE_PAD_MULTIPLE) * TILE_PAD_MULTIPLE
        }

        internal fun floatToColorByte(value: Float): Int {
            if (value.isNaN() || value <= 0f) return 0
            if (value >= 1f) return 255
            return (value * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

        private val BYTE_TO_FP16: ShortArray = ShortArray(256) { v ->
            Fp16Conversions.floatToFp16(v / 255f)
        }

        private val FP16_TO_UINT8: ByteArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
            ByteArray(65536) { bits ->
                floatToColorByte(Fp16Conversions.fp16ToFloat(bits.toShort())).toByte()
            }
        }

        internal fun fillTileFloat16(
            srcPixels: IntArray,
            srcWidth: Int,
            tileLeft: Int,
            tileTop: Int,
            tileW: Int,
            tileH: Int,
            paddedW: Int,
            paddedH: Int,
            dst: ShortBuffer,
        ) {
            val planeSize = paddedW * paddedH
            val plane2 = planeSize * 2
            val byteToFp16 = BYTE_TO_FP16
            for (py in 0 until paddedH) {
                val srcY = tileTop + min(py, tileH - 1)
                val srcRowOffset = srcY * srcWidth
                val dstRowOffset = py * paddedW
                for (px in 0 until paddedW) {
                    val srcX = tileLeft + min(px, tileW - 1)
                    val argb = srcPixels[srcRowOffset + srcX]
                    val idx = dstRowOffset + px
                    dst.put(idx, byteToFp16[(argb ushr 16) and 0xFF])
                    dst.put(planeSize + idx, byteToFp16[(argb ushr 8) and 0xFF])
                    dst.put(plane2 + idx, byteToFp16[argb and 0xFF])
                }
            }
        }

        internal fun fillTileFloat32(
            srcPixels: IntArray,
            srcWidth: Int,
            tileLeft: Int,
            tileTop: Int,
            tileW: Int,
            tileH: Int,
            paddedW: Int,
            paddedH: Int,
            dst: FloatBuffer,
        ) {
            val planeSize = paddedW * paddedH
            val plane2 = planeSize * 2
            for (py in 0 until paddedH) {
                val srcY = tileTop + min(py, tileH - 1)
                val srcRowOffset = srcY * srcWidth
                val dstRowOffset = py * paddedW
                for (px in 0 until paddedW) {
                    val srcX = tileLeft + min(px, tileW - 1)
                    val argb = srcPixels[srcRowOffset + srcX]
                    val idx = dstRowOffset + px
                    dst.put(idx, ((argb ushr 16) and 0xFF) / 255f)
                    dst.put(planeSize + idx, ((argb ushr 8) and 0xFF) / 255f)
                    dst.put(plane2 + idx, (argb and 0xFF) / 255f)
                }
            }
        }

        internal fun stitchTileOutput(
            output: JaNaiOutputTensorData,
            outTensorW: Int,
            outTensorH: Int,
            tileLeft: Int,
            tileTop: Int,
            validLeft: Int,
            validTop: Int,
            validRight: Int,
            validBottom: Int,
            scale: Int,
            outPixels: IntArray,
            outWidth: Int,
        ) {
            val outPlane = outTensorW * outTensorH
            val outPlane2 = outPlane * 2
            when (output) {
                is JaNaiOutputTensorData.Float16 -> {
                    val buf = output.buffer
                    val base = buf.position()
                    val fp16ToUint8 = FP16_TO_UINT8
                    for (oy in validTop until validBottom) {
                        val globalY = tileTop * scale + oy
                        val dstRow = globalY * outWidth
                        val srcRow = oy * outTensorW
                        for (ox in validLeft until validRight) {
                            val globalX = tileLeft * scale + ox
                            val srcIdx = base + srcRow + ox
                            val r = fp16ToUint8[buf.get(srcIdx).toInt() and 0xFFFF].toInt() and 0xFF
                            val g = fp16ToUint8[buf.get(srcIdx + outPlane).toInt() and 0xFFFF].toInt() and 0xFF
                            val b = fp16ToUint8[buf.get(srcIdx + outPlane2).toInt() and 0xFFFF].toInt() and 0xFF
                            outPixels[dstRow + globalX] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }
                }

                is JaNaiOutputTensorData.Float32 -> {
                    val buf = output.buffer
                    val base = buf.position()
                    for (oy in validTop until validBottom) {
                        val globalY = tileTop * scale + oy
                        val dstRow = globalY * outWidth
                        val srcRow = oy * outTensorW
                        for (ox in validLeft until validRight) {
                            val globalX = tileLeft * scale + ox
                            val srcIdx = base + srcRow + ox
                            val r = floatToColorByte(buf.get(srcIdx))
                            val g = floatToColorByte(buf.get(srcIdx + outPlane))
                            val b = floatToColorByte(buf.get(srcIdx + outPlane2))
                            outPixels[dstRow + globalX] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }
                }
            }
        }

        internal fun argbToDirectRgbaBuffer(argbPixels: IntArray): ByteBuffer {
            val buffer = ByteBuffer.allocateDirect(argbPixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            val ints = buffer.asIntBuffer()
            for (i in argbPixels.indices) {
                val argb = argbPixels[i]
                ints.put(
                    (argb and 0xFF00FF00.toInt()) or
                        ((argb and 0x00FF0000) ushr 16) or
                        ((argb and 0x000000FF) shl 16),
                )
            }
            buffer.rewind()
            return buffer
        }
    }
}

private fun JaNaiSkipReason.toUpscaleSkipReason(): JaNaiUpscaleSkipReason = when (this) {
    JaNaiSkipReason.INVALID_DIMENSIONS -> JaNaiUpscaleSkipReason.INVALID_DIMENSIONS
    JaNaiSkipReason.ALREADY_HIGH_RES -> JaNaiUpscaleSkipReason.ALREADY_HIGH_RES
    JaNaiSkipReason.EXCEEDS_RAM_BUDGET -> JaNaiUpscaleSkipReason.EXCEEDS_RAM_BUDGET
}

private object AndroidJaNaiBitmapCodec : JaNaiBitmapCodec {

    override fun decodeBounds(rawBytes: ByteArray): JaNaiImageBounds? {
        val opts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        return JaNaiImageBounds(width = opts.outWidth, height = opts.outHeight)
    }

    override fun decodeRgba(rawBytes: ByteArray): JaNaiDecodedRgba? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            JaNaiDecodedRgba(width = width, height = height, pixels = pixels)
        } finally {
            bitmap.recycle()
        }
    }

    override fun encodePng(pixels: IntArray, width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return try {
            val out = ByteArrayOutputStream((width * height).coerceAtLeast(4096))
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IllegalStateException("Bitmap.compress(PNG) returned false for ${width}x$height")
            }
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}

private class AndroidJaNaiOrtRuntime(
    private val nativeLibraryDir: String?,
) : JaNaiOrtRuntime {

    override fun createRunOptions(): JaNaiOrtRunOptions =
        AndroidRunOptionsWrapper(OrtSession.RunOptions())

    override fun createSession(
        modelFile: File,
        variant: JaNaiModelVariant,
        budget: DevicePerformanceBudget,
    ): JaNaiOrtSessionHandle {
        val env = OrtEnvironment.getEnvironment()
        try {
            env.setTelemetry(false)
        } catch (_: Throwable) {
        }
        val created = JaNaiExecutionProvider.createSession(
            env = env,
            modelFile = modelFile,
            variant = variant,
            budget = budget,
            nativeLibraryDir = nativeLibraryDir,
        )
        val session = created.session
        return try {
            val inputEntry = session.inputInfo.entries.firstOrNull()
                ?: throw IllegalStateException("ONNX model ${modelFile.name} has no inputs")
            val outputEntry = session.outputInfo.entries.firstOrNull()
                ?: throw IllegalStateException("ONNX model ${modelFile.name} has no outputs")
            val inputType = (inputEntry.value.info as? TensorInfo)?.type ?: OnnxJavaType.FLOAT
            val outputType = (outputEntry.value.info as? TensorInfo)?.type ?: OnnxJavaType.FLOAT

            AndroidSessionHandle(
                env = env,
                session = session,
                sessionOptions = created.options,
                inputMeta = JaNaiTensorMeta(name = inputEntry.key, type = inputType),
                outputMeta = JaNaiTensorMeta(name = outputEntry.key, type = outputType),
            )
        } catch (t: Throwable) {
            runCatching { session.close() }
            runCatching { created.options.close() }
            throw t
        }
    }

    private class AndroidRunOptionsWrapper(
        val delegate: OrtSession.RunOptions,
    ) : JaNaiOrtRunOptions {
        override fun setTerminate(terminate: Boolean) {
            delegate.setTerminate(terminate)
        }

        override fun close() {
            delegate.close()
        }
    }

    private class AndroidSessionHandle(
        private val env: OrtEnvironment,
        private val session: OrtSession,
        private val sessionOptions: JaNaiClosableSessionOptions,
        override val inputMeta: JaNaiTensorMeta,
        override val outputMeta: JaNaiTensorMeta,
    ) : JaNaiOrtSessionHandle {

        override fun runFloat16(
            inputName: String,
            inputBuffer: ShortBuffer,
            shape: LongArray,
            runOptions: JaNaiOrtRunOptions,
            consumer: (JaNaiOutputTensorData) -> Unit,
        ) {
            val rawOptions = (runOptions as AndroidRunOptionsWrapper).delegate
            OnnxTensor.createTensor(env, inputBuffer, shape, OnnxJavaType.FLOAT16).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor), rawOptions).use { result ->
                    consumer(extractOutput(result))
                }
            }
        }

        override fun runFloat32(
            inputName: String,
            inputBuffer: FloatBuffer,
            shape: LongArray,
            runOptions: JaNaiOrtRunOptions,
            consumer: (JaNaiOutputTensorData) -> Unit,
        ) {
            val rawOptions = (runOptions as AndroidRunOptionsWrapper).delegate
            OnnxTensor.createTensor(env, inputBuffer, shape).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor), rawOptions).use { result ->
                    consumer(extractOutput(result))
                }
            }
        }

        private fun extractOutput(result: OrtSession.Result): JaNaiOutputTensorData {
            val outTensor = result[0] as OnnxTensor
            val info = outTensor.info
            val shape = info.shape
            val actualType = info.type
            return if (actualType == OnnxJavaType.FLOAT16) {
                JaNaiOutputTensorData.Float16(buffer = outTensor.shortBuffer, shape = shape)
            } else {
                JaNaiOutputTensorData.Float32(buffer = outTensor.floatBuffer, shape = shape)
            }
        }

        override fun close() {
            // The session must close before the SessionOptions it was created from:
            // ONNX Runtime requires the options to outlive their session.
            try {
                session.close()
            } finally {
                runCatching { sessionOptions.close() }
            }
        }
    }
}
