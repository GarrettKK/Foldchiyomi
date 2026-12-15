package eu.kanade.tachiyomi.ui.reader.upscale

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.platform.Fp16Conversions
import ai.onnxruntime.providers.NNAPIFlags
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceBudget
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceTier
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.EnumSet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class JaNaiPageUpscalerPipelineTest {

    @TempDir
    lateinit var tempDir: File

    private val constrainedBudget = DevicePerformanceBudget(
        tier = DevicePerformanceTier.CONSTRAINED,
        artCnnTileSize = 256,
        preloadAhead = 1,
        preloadBehind = 1,
        decodedCacheCap = 4,
        allowPageLevelNeuralBake = false,
    )

    private val balancedBudget = DevicePerformanceBudget(
        tier = DevicePerformanceTier.BALANCED,
        artCnnTileSize = 384,
        preloadAhead = 2,
        preloadBehind = 1,
        decodedCacheCap = 6,
        allowPageLevelNeuralBake = false,
    )

    private val flagshipBudget = DevicePerformanceBudget(
        tier = DevicePerformanceTier.FLAGSHIP,
        artCnnTileSize = 512,
        preloadAhead = 4,
        preloadBehind = 2,
        decodedCacheCap = 10,
        allowPageLevelNeuralBake = true,
    )

    // -------------------------------------------------------------------------
    // 1. FP16 <-> FP32 conversion parity & direct tensor buffer reuse
    // -------------------------------------------------------------------------

    @Test
    fun `Fp16Conversions round-trips all 256 byte steps with zero drift and floatToColorByte clamps NaN and Inf`() {
        for (byteVal in 0..255) {
            val normalized = byteVal / 255f
            val fp16 = Fp16Conversions.floatToFp16(normalized)
            val restored = Fp16Conversions.fp16ToFloat(fp16)
            JaNaiPageUpscaler.floatToColorByte(restored) shouldBe byteVal
        }

        JaNaiPageUpscaler.floatToColorByte(Float.NaN) shouldBe 0
        JaNaiPageUpscaler.floatToColorByte(Float.NEGATIVE_INFINITY) shouldBe 0
        JaNaiPageUpscaler.floatToColorByte(-0.25f) shouldBe 0
        JaNaiPageUpscaler.floatToColorByte(Float.POSITIVE_INFINITY) shouldBe 255
        JaNaiPageUpscaler.floatToColorByte(1.5f) shouldBe 255
        JaNaiPageUpscaler.floatToColorByte(Fp16Conversions.fp16ToFloat(Fp16Conversions.floatToFp16(0f))) shouldBe 0
        JaNaiPageUpscaler.floatToColorByte(Fp16Conversions.fp16ToFloat(Fp16Conversions.floatToFp16(1f))) shouldBe 255
    }

    @Test
    fun `fillTileFloat16 and stitchTileOutput LUTs match Fp16Conversions identically across all inputs`() {
        // Exhaustive encode check: all 256 byte values in R, G, B channels
        val encodePixels = IntArray(256) { v -> (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        val shortDst = ByteBuffer.allocateDirect(3 * 256 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        JaNaiPageUpscaler.fillTileFloat16(
            srcPixels = encodePixels,
            srcWidth = 256,
            tileLeft = 0,
            tileTop = 0,
            tileW = 256,
            tileH = 1,
            paddedW = 256,
            paddedH = 1,
            dst = shortDst,
        )
        for (v in 0..255) {
            val expected = Fp16Conversions.floatToFp16(v / 255f)
            shortDst.get(v) shouldBe expected
            shortDst.get(256 + v) shouldBe expected
            shortDst.get(512 + v) shouldBe expected
        }

        // Exhaustive decode check: all 65,536 IEEE 754 FP16 bit patterns in R, G, B planes
        val outBuf = ByteBuffer.allocateDirect(3 * 65536 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (bits in 0 until 65536) {
            val s = bits.toShort()
            outBuf.put(bits, s)
            outBuf.put(65536 + bits, s)
            outBuf.put(131072 + bits, s)
        }
        val outPixels = IntArray(65536)
        JaNaiPageUpscaler.stitchTileOutput(
            output = JaNaiOutputTensorData.Float16(buffer = outBuf, shape = longArrayOf(1L, 3L, 256L, 256L)),
            outTensorW = 256,
            outTensorH = 256,
            tileLeft = 0,
            tileTop = 0,
            validLeft = 0,
            validTop = 0,
            validRight = 256,
            validBottom = 256,
            scale = 1,
            outPixels = outPixels,
            outWidth = 256,
        )
        for (bits in 0 until 65536) {
            val expectedByte = JaNaiPageUpscaler.floatToColorByte(Fp16Conversions.fp16ToFloat(bits.toShort()))
            val expectedPixel = (0xFF shl 24) or (expectedByte shl 16) or (expectedByte shl 8) or expectedByte
            outPixels[bits] shouldBe expectedPixel
        }
    }

    @Test
    fun `TileInputWorkspace reuses direct native-order buffers without reallocating for smaller edge tiles`() {
        val workspace = TileInputWorkspace(initialCapacityBytes = 3 * 256 * 256 * 2)
        val initialBuffer = workspace.byteBuffer
        initialBuffer.isDirect shouldBe true
        initialBuffer.order() shouldBe ByteOrder.nativeOrder()

        val firstTileElems = 3 * 240 * 240
        val shortFirst = workspace.prepareShortBuffer(firstTileElems)
        shortFirst.isDirect shouldBe true
        shortFirst.order() shouldBe ByteOrder.nativeOrder()
        shortFirst.position() shouldBe 0
        shortFirst.limit() shouldBe firstTileElems
        shortFirst.remaining() shouldBe firstTileElems
        (workspace.byteBuffer === initialBuffer) shouldBe true

        val edgeTileElems = 3 * 128 * 48
        val shortEdge = workspace.prepareShortBuffer(edgeTileElems)
        shortEdge.isDirect shouldBe true
        shortEdge.order() shouldBe ByteOrder.nativeOrder()
        shortEdge.position() shouldBe 0
        shortEdge.limit() shouldBe edgeTileElems
        shortEdge.remaining() shouldBe edgeTileElems
        (workspace.byteBuffer === initialBuffer) shouldBe true

        // Reallocates safely only if capacity grows past initial bytes
        val fp32Elems = 3 * 256 * 256
        val floatBuf = workspace.prepareFloatBuffer(fp32Elems)
        floatBuf.isDirect shouldBe true
        floatBuf.order() shouldBe ByteOrder.nativeOrder()
        floatBuf.position() shouldBe 0
        floatBuf.limit() shouldBe fp32Elems
    }

    @Test
    fun `dynamic TensorInfo inspection supports FLOAT16 FLOAT32 and mixed input-output dtypes`() {
        val width = 40
        val height = 36
        val srcPixels = IntArray(width * height) { i ->
            val r = (i * 7) and 0xFF
            val g = (i * 13) and 0xFF
            val b = (i * 29) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val combos = listOf(
            OnnxJavaType.FLOAT16 to OnnxJavaType.FLOAT16,
            OnnxJavaType.FLOAT to OnnxJavaType.FLOAT,
            OnnxJavaType.FLOAT16 to OnnxJavaType.FLOAT,
            OnnxJavaType.FLOAT to OnnxJavaType.FLOAT16,
        )

        combos.forEach { (inType, outType) ->
            val modelDir = File(tempDir, "dtype-${inType.name}-${outType.name}").apply { mkdirs() }
            val runtime = FakeOrtRuntime(
                inputType = inType,
                outputType = outType,
                tileVerifier = Nearest2xVerifier(injectMarginSentinels = false),
            )
            val codec = FakeBitmapCodec(width = width, height = height, pixels = srcPixels)
            val upscaler = JaNaiPageUpscaler(
                modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
                upscaledPageCache = null,
                coordinator = null,
                bitmapCodec = codec,
                ortRuntime = runtime,
            )

            val outcome = upscaler.maybeUpscaleBytes(
                pageIdentity = null,
                rawBytes = VALID_PNG_BYTES,
                budget = constrainedBudget,
            ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()

            outcome.outputWidth shouldBe width * 2
            outcome.outputHeight shouldBe height * 2
            codec.lastEncodedWidth shouldBe width * 2
            codec.lastEncodedHeight shouldBe height * 2
            codec.lastEncodedPixels!! shouldBe expectedNearest2x(srcPixels, width, height)
            runtime.recordedInputBufferIsDirect shouldBe true
        }
    }

    // -------------------------------------------------------------------------
    // 2. Tile padding to multiple of 16, edge replication, crop & stitch
    // -------------------------------------------------------------------------

    @Test
    fun `padToMultipleOf16 aligns dimensions cleanly`() {
        JaNaiPageUpscaler.padToMultipleOf16(1) shouldBe 16
        JaNaiPageUpscaler.padToMultipleOf16(16) shouldBe 16
        JaNaiPageUpscaler.padToMultipleOf16(17) shouldBe 32
        JaNaiPageUpscaler.padToMultipleOf16(41) shouldBe 48
        JaNaiPageUpscaler.padToMultipleOf16(129) shouldBe 144
        JaNaiPageUpscaler.padToMultipleOf16(256) shouldBe 256
        JaNaiPageUpscaler.padToMultipleOf16(512) shouldBe 512
    }

    @Test
    fun `784x1145 odd-height page pads to multiple of 16 edge-replicates and strips padded and overlap sentinels`() {
        verifyTiled2xUpscale(width = 784, height = 1145, budget = constrainedBudget, grayscale = true)
    }

    @Test
    fun `odd-both-axes 273x291 and sub-tile 100x73 pages stitch exact 2x pixels with zero sentinel leaks`() {
        verifyTiled2xUpscale(width = 273, height = 291, budget = constrainedBudget, grayscale = false)
        verifyTiled2xUpscale(width = 100, height = 73, budget = constrainedBudget, grayscale = false)
        verifyTiled2xUpscale(width = 513, height = 529, budget = constrainedBudget, grayscale = false)
    }

    private fun verifyTiled2xUpscale(
        width: Int,
        height: Int,
        budget: DevicePerformanceBudget,
        grayscale: Boolean,
    ) {
        val srcPixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            if (grayscale) {
                val lum = (x * 3 + y * 5) and 0xFF
                (0xFF shl 24) or (lum shl 16) or (lum shl 8) or lum
            } else {
                val r = (x * 7 + y) and 0xFF
                val g = (y * 11 + 30) and 0xFF
                val b = ((x xor y) * 13) and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val modelDir = File(tempDir, "stitch-${width}x$height").apply { mkdirs() }
        val seenShapes = CopyOnWriteArrayList<Pair<Int, Int>>()
        val policyDecision = JaNaiUpscalePolicy.evaluatePage(
            width = width,
            height = height,
            isGrayscale = grayscale,
            budget = budget,
        ).shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()
        val expectedTiles = computeExpectedTiles(
            width = width,
            height = height,
            tileSize = policyDecision.tileSize,
            overlap = policyDecision.overlapPx,
        )
        val verifier = Nearest2xVerifier(
            injectMarginSentinels = true,
            expectedTiles = expectedTiles,
            onTileObserved = { paddedW, paddedH ->
                seenShapes += paddedW to paddedH
                (paddedW % 16) shouldBe 0
                (paddedH % 16) shouldBe 0
            },
        )
        val runtime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = verifier,
        )
        val codec = FakeBitmapCodec(width = width, height = height, pixels = srcPixels)
        val upscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, JaNaiModelVariant.entries.toSet()),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = runtime,
        )

        val outcome = upscaler.maybeUpscaleBytes(
            pageIdentity = null,
            rawBytes = VALID_PNG_BYTES,
            budget = budget,
        ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()

        outcome.sourceWidth shouldBe width
        outcome.sourceHeight shouldBe height
        outcome.outputWidth shouldBe width * 2
        outcome.outputHeight shouldBe height * 2

        val actual = codec.lastEncodedPixels!!
        val expected = expectedNearest2x(srcPixels, width, height)
        actual.size shouldBe expected.size
        actual shouldBe expected
        seenShapes.size shouldBe expectedTiles.size

        // Confirm bottom edge tile padding for 784x1145: tileH=41 padded to 48
        if (width == 784 && height == 1145) {
            seenShapes.any { (_, paddedH) -> paddedH == 48 } shouldBe true
        }
    }

    private data class ExpectedTile(
        val tileW: Int,
        val tileH: Int,
        val paddedW: Int,
        val paddedH: Int,
        val validLeft: Int,
        val validTop: Int,
        val validRight: Int,
        val validBottom: Int,
    )

    private fun computeExpectedTiles(
        width: Int,
        height: Int,
        tileSize: Int,
        overlap: Int,
    ): List<ExpectedTile> {
        val scale = JaNaiUpscalePolicy.SCALE_FACTOR
        val step = (tileSize - overlap * 2).coerceAtLeast(64)
        val tiles = mutableListOf<ExpectedTile>()
        var y = 0
        while (y < height) {
            val tileTop = (y - overlap).coerceAtLeast(0)
            val tileBottom = kotlin.math.min(y + step + overlap, height)
            val tileH = tileBottom - tileTop
            val paddedH = JaNaiPageUpscaler.padToMultipleOf16(tileH)
            var x = 0
            while (x < width) {
                val tileLeft = (x - overlap).coerceAtLeast(0)
                val tileRight = kotlin.math.min(x + step + overlap, width)
                val tileW = tileRight - tileLeft
                val paddedW = JaNaiPageUpscaler.padToMultipleOf16(tileW)
                tiles += ExpectedTile(
                    tileW = tileW,
                    tileH = tileH,
                    paddedW = paddedW,
                    paddedH = paddedH,
                    validLeft = (x - tileLeft) * scale,
                    validTop = (y - tileTop) * scale,
                    validRight = (kotlin.math.min(x + step, width) - tileLeft) * scale,
                    validBottom = (kotlin.math.min(y + step, height) - tileTop) * scale,
                )
                x += step
            }
            y += step
        }
        return tiles
    }

    // -------------------------------------------------------------------------
    // 3. Execution Provider planning, QNN probe, SessionOptions close & CPU retry
    // -------------------------------------------------------------------------

    @Test
    fun `FP16 on ARM uses XNNPACK skips NNAPI disables spinning and respects tier CPU arena and threads`() {
        val providers = EnumSet.of(OrtProvider.CPU, OrtProvider.NNAPI, OrtProvider.XNNPACK)

        val constrainedPlan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP16,
            budget = constrainedBudget,
            availableProviders = providers,
            isArmAbi = true,
            availableProcessors = 8,
        )
        constrainedPlan.primaryBackend shouldBe JaNaiExecutionBackend.XNNPACK
        constrainedPlan.xnnpackIntraOpThreads shouldBe 2
        constrainedPlan.intraOpNumThreads shouldBe 1
        constrainedPlan.interOpNumThreads shouldBe 1
        constrainedPlan.sequentialExecution shouldBe true
        constrainedPlan.memoryPatternOptimization shouldBe true
        constrainedPlan.cpuArenaAllocator shouldBe false
        constrainedPlan.allowIntraOpSpinning shouldBe false
        constrainedPlan.allowInterOpSpinning shouldBe false
        constrainedPlan.nnapiFlags.isEmpty() shouldBe true

        val recording = RecordingSessionOptions()
        val applied = JaNaiExecutionProvider.applyPlan(recording, constrainedPlan)
        applied shouldBe JaNaiExecutionBackend.XNNPACK
        recording.optimizationAllSet shouldBe true
        recording.sequentialSet shouldBe true
        recording.intraOpThreads shouldBe 1
        recording.interOpThreads shouldBe 1
        recording.memoryPattern shouldBe true
        recording.nnapiCalls shouldBe 0
        recording.xnnpackCalls shouldBe listOf(mapOf("intra_op_num_threads" to "2"))
        recording.cpuArenaEnabled shouldBe false
        recording.configEntries[JaNaiExecutionProvider.CONFIG_INTRA_OP_ALLOW_SPINNING] shouldBe "0"
        recording.configEntries[JaNaiExecutionProvider.CONFIG_INTER_OP_ALLOW_SPINNING] shouldBe "0"

        val flagshipPlan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP16,
            budget = flagshipBudget,
            availableProviders = providers,
            isArmAbi = true,
            availableProcessors = 8,
        )
        flagshipPlan.xnnpackIntraOpThreads shouldBe 4
        flagshipPlan.cpuArenaAllocator shouldBe true
    }

    @Test
    fun `FP16 on non-ARM uses CPU and FP32 configures NNAPI with USE_FP16 and CPU_DISABLED`() {
        val providers = EnumSet.of(OrtProvider.CPU, OrtProvider.NNAPI, OrtProvider.XNNPACK)

        val x86Plan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP16,
            budget = flagshipBudget,
            availableProviders = providers,
            isArmAbi = false,
            availableProcessors = 8,
        )
        x86Plan.primaryBackend shouldBe JaNaiExecutionBackend.CPU
        x86Plan.intraOpNumThreads shouldBe 4
        x86Plan.nnapiFlags.isEmpty() shouldBe true

        val fp32Plan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP32,
            budget = flagshipBudget,
            availableProviders = providers,
            isArmAbi = true,
            availableProcessors = 8,
        )
        fp32Plan.primaryBackend shouldBe JaNaiExecutionBackend.NNAPI
        fp32Plan.nnapiFlags shouldBe EnumSet.of(NNAPIFlags.USE_FP16, NNAPIFlags.CPU_DISABLED)
    }

    @Test
    fun `probeQnnSupport gates on both OrtProvider QNN and backend so library and falls back cleanly on error`() {
        val standardOrtProviders = EnumSet.of(OrtProvider.CPU, OrtProvider.NNAPI, OrtProvider.XNNPACK)
        val withoutQnnProvider = JaNaiExecutionProvider.probeQnnSupport(
            availableProviders = standardOrtProviders,
            nativeLibraryDir = "/app/lib/arm64",
            fileExists = { path -> path == "/vendor/lib64/libQnnHtp.so" },
        )
        withoutQnnProvider.providerCompiledIn shouldBe false
        withoutQnnProvider.isAvailable shouldBe false

        val withQnnProviders = EnumSet.of(OrtProvider.CPU, OrtProvider.XNNPACK, OrtProvider.QNN)
        val availableQnn = JaNaiExecutionProvider.probeQnnSupport(
            availableProviders = withQnnProviders,
            nativeLibraryDir = "/app/lib/arm64",
            fileExists = { path -> path == "/vendor/lib64/libQnnHtp.so" },
        )
        availableQnn.providerCompiledIn shouldBe true
        availableQnn.backendLibPath shouldBe "/vendor/lib64/libQnnHtp.so"
        availableQnn.isAvailable shouldBe true

        val qnnPlan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP16,
            budget = flagshipBudget,
            availableProviders = withQnnProviders,
            isArmAbi = true,
            availableProcessors = 8,
            qnnSupport = availableQnn,
        )
        qnnPlan.primaryBackend shouldBe JaNaiExecutionBackend.QNN

        val throwingQnnOptions = RecordingSessionOptions(throwOnQnn = true)
        val fallbackBackend = JaNaiExecutionProvider.applyPlan(throwingQnnOptions, qnnPlan)
        fallbackBackend shouldBe JaNaiExecutionBackend.XNNPACK
    }

    @Test
    fun `createSessionWithFactory closes failed attempt SessionOptions keeps successful ones open and retries CPU-only when EP session creation fails`() {
        val providers = EnumSet.of(OrtProvider.CPU, OrtProvider.NNAPI, OrtProvider.XNNPACK)
        val plan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP16,
            budget = constrainedBudget,
            availableProviders = providers,
            isArmAbi = true,
            availableProcessors = 8,
        )
        val cpuPlan = JaNaiExecutionProvider.buildSessionPlan(
            precision = JaNaiTensorPrecision.FP16,
            budget = constrainedBudget,
            availableProviders = providers,
            isArmAbi = true,
            availableProcessors = 8,
            cpuOnlyFallback = true,
        )

        val createdOpts = mutableListOf<RecordingSessionOptions>()
        val attempts = AtomicInteger(0)
        val created = JaNaiExecutionProvider.createSessionWithFactory(
            modelPath = "/tmp/model.onnx",
            plan = plan,
            cpuFallbackPlan = cpuPlan,
            optionsFactory = { RecordingSessionOptions().also { createdOpts += it } },
            sessionCreator = { _, _ ->
                if (attempts.incrementAndGet() == 1) {
                    throw OrtException("EP graph partitioning failed")
                }
                "cpu-session"
            },
        )

        created.session shouldBe "cpu-session"
        created.backend shouldBe JaNaiExecutionBackend.CPU
        createdOpts.size shouldBe 2
        // The failed attempt's options own nothing and are closed before the retry.
        createdOpts[0].closed shouldBe true
        // The successful attempt's options must outlive the session: ownership moved
        // to the returned handle, so they are still open here.
        createdOpts[1].closed shouldBe false
        created.options shouldBe createdOpts[1]
        createdOpts[0].xnnpackCalls.size shouldBe 1
        createdOpts[1].xnnpackCalls.size shouldBe 0
    }

    @Test
    fun `LRU session cache holds 1 session on CONSTRAINED and 2 on FLAGSHIP closing evicted sessions`() {
        val modelDir = File(tempDir, "lru-sessions").apply { mkdirs() }
        val runtime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val codec = FakeDynamicCodec(
            boundsQueue = ArrayDeque(),
            decodedQueue = ArrayDeque(
                listOf(
                    // 1st: Color -> ILLUSTRATION_V3_SPAN_S_DENOISE
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (200 shl 16) }),
                    // 2nd: B&W -> MANGA_1200P
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }),
                    // 3rd: Color again -> hits cache on FLAGSHIP, reloads on CONSTRAINED
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (200 shl 16) }),
                ),
            ),
        )

        // CONSTRAINED: max 1 session -> evicts & closes Color before opening B&W, reloads Color on 3rd
        val constrainedUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, JaNaiModelVariant.entries.toSet()),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = runtime,
        )
        repeat(3) {
            constrainedUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget)
                .shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        }
        runtime.sessionsCreated shouldBe 3
        runtime.closedSessionsCount shouldBe 2 // 1 active cached, 2 evicted & closed

        // FLAGSHIP: max 2 sessions -> B&W <-> Color alternations hit cache without reopening!
        val flagshipRuntime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val flagshipCodec = FakeDynamicCodec(
            boundsQueue = ArrayDeque(),
            decodedQueue = ArrayDeque(
                listOf(
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (200 shl 16) }),
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }),
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (200 shl 16) }),
                    JaNaiDecodedRgba(64, 64, IntArray(64 * 64) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }),
                ),
            ),
        )
        val flagshipUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, JaNaiModelVariant.entries.toSet()),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = flagshipCodec,
            ortRuntime = flagshipRuntime,
        )
        repeat(4) {
            flagshipUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, flagshipBudget)
                .shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        }
        flagshipRuntime.sessionsCreated shouldBe 2
        flagshipRuntime.closedSessionsCount shouldBe 0
    }

    // -------------------------------------------------------------------------
    // 4. Format guard, pre-decode cache hit, missing-weights, OOM & lifecycle
    // -------------------------------------------------------------------------

    @Test
    fun `format guard skips animated GIF APNG WebP JXL and HDR Gainmap before BitmapFactory and weights`() {
        val emptyDir = File(tempDir, "format-guard-empty").apply { mkdirs() }
        val codec = CountingStubCodec()
        val runtime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val upscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(emptyDir, installedVariants = emptySet()),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = runtime,
        )

        val gifBytes = "GIF89a\u0001\u0000\u0001\u0000".encodeToByteArray()
        val apngBytes = buildMinimalPng(includeActl = true, includeCicpPq = false)
        val animWebpBytes = buildAnimatedWebp()
        val jxlCodestream = byteArrayOf(0xFF.toByte(), 0x0A, 0x00, 0x00)
        val jxlIsobmff = byteArrayOf(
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
        val hdrJpegBytes = buildHdrXmpJpeg()
        val hdrAvifBytes = buildPqAvif()

        upscaler.maybeUpscaleBytes(null, gifBytes, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.ANIMATED_IMAGE)
        upscaler.maybeUpscaleBytes(null, apngBytes, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.ANIMATED_IMAGE)
        upscaler.maybeUpscaleBytes(null, animWebpBytes, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.ANIMATED_IMAGE)
        upscaler.maybeUpscaleBytes(null, jxlCodestream, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.UNSUPPORTED_FORMAT)
        upscaler.maybeUpscaleBytes(null, jxlIsobmff, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.UNSUPPORTED_FORMAT)
        upscaler.maybeUpscaleBytes(null, hdrJpegBytes, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.HDR_OR_GAINMAP)
        upscaler.maybeUpscaleBytes(null, hdrAvifBytes, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.HDR_OR_GAINMAP)

        // Source metadata hint skip also triggers before weights check
        upscaler.maybeUpscaleBytes(
            pageIdentity = null,
            rawBytes = VALID_PNG_BYTES,
            budget = constrainedBudget,
            sourceHint = JaNaiSourceMetadataHint(width = 1988, height = 3057),
        ) shouldBe JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.ALREADY_HIGH_RES)

        codec.decodeBoundsCalls shouldBe 0
        codec.decodeRgbaCalls shouldBe 0
        runtime.sessionsCreated shouldBe 0
    }

    @Test
    fun `pre-decode cache hit returns upscaled bytes without calling decodeBounds decodeRgba or ORT`() {
        val modelDir = File(tempDir, "cache-hit-models").apply { mkdirs() }
        val cacheDir = File(tempDir, "cache-hit-disk")
        val cache = JaNaiUpscaledPageCache(cacheDir, maxSizeBytes = 16L * 1024L * 1024L)
        val runtime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val codec = FakeBitmapCodec(
            width = 128,
            height = 128,
            pixels = IntArray(128 * 128) { (0xFF shl 24) or (120 shl 16) or (120 shl 8) or 120 },
        )
        val upscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.MANGA_1200P)),
            upscaledPageCache = cache,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = runtime,
        )

        val identity = JaNaiPageIdentity(sourceId = 1L, mangaId = 99L, chapterKey = "id:44", pageIndex = 0)
        val rawPng = buildMinimalPng(includeActl = false, includeCicpPq = false)

        val missOutcome = upscaler.maybeUpscaleBytes(identity, rawPng, constrainedBudget)
            .shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        missOutcome.fromCache shouldBe false
        codec.decodeBoundsCalls shouldBe 1
        codec.decodeRgbaCalls shouldBe 1
        runtime.runCalls shouldBe 1

        // Revisit: hits disk cache directly with zero BitmapFactory and zero ONNX runs
        val hitOutcome = upscaler.maybeUpscaleBytes(identity, rawPng, constrainedBudget)
            .shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        hitOutcome.fromCache shouldBe true
        hitOutcome.bytes shouldBe missOutcome.bytes
        hitOutcome.variant shouldBe JaNaiModelVariant.MANGA_1200P
        codec.decodeBoundsCalls shouldBe 1
        codec.decodeRgbaCalls shouldBe 1
        runtime.runCalls shouldBe 1
    }

    @Test
    fun `direct RGBA mode skips synchronous PNG encode and redundant decodeBounds then persists cache asynchronously`() {
        val modelDir = File(tempDir, "direct-rgba-models").apply { mkdirs() }
        val cacheDir = File(tempDir, "direct-rgba-cache")
        val cache = JaNaiUpscaledPageCache(cacheDir, maxSizeBytes = 16L * 1024L * 1024L)
        val runtime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val gateEncode = CountDownLatch(1)
        val encodeCount = AtomicInteger(0)
        val codec = FakeBitmapCodec(
            width = 64,
            height = 64,
            pixels = IntArray(64 * 64) { (0xFF shl 24) or (190 shl 16) or (90 shl 8) or 45 },
            onEncodePng = {
                gateEncode.await(3, TimeUnit.SECONDS)
                encodeCount.incrementAndGet()
            },
        )
        val upscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = cache,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = runtime,
        )

        val identity = JaNaiPageIdentity(sourceId = 2L, mangaId = 108L, chapterKey = "id:77", pageIndex = 1)
        val rawPng = buildMinimalPng(includeActl = false, includeCicpPq = false)

        val directOutcome = upscaler.maybeUpscaleBytes(
            pageIdentity = identity,
            rawBytes = rawPng,
            budget = constrainedBudget,
            sourceHint = JaNaiSourceMetadataHint(width = 64, height = 64),
            skipSynchronousPngEncode = true,
        ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()

        directOutcome.fromCache shouldBe false
        directOutcome.bytes.size shouldBe 0
        directOutcome.rgbaPixels?.size shouldBe (128 * 128)
        directOutcome.outputWidth shouldBe 128
        directOutcome.outputHeight shouldBe 128
        codec.decodeBoundsCalls shouldBe 0
        codec.decodeRgbaCalls shouldBe 1
        encodeCount.get() shouldBe 0

        gateEncode.countDown()
        kotlinx.coroutines.runBlocking {
            upscaler.awaitPendingCacheWritesForTest()
        }
        encodeCount.get() shouldBe 1

        val cachedOutcome = upscaler.maybeUpscaleBytes(
            pageIdentity = identity,
            rawBytes = rawPng,
            budget = constrainedBudget,
            sourceHint = JaNaiSourceMetadataHint(width = 64, height = 64),
            skipSynchronousPngEncode = true,
        ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        cachedOutcome.fromCache shouldBe true
        cachedOutcome.rgbaPixels shouldBe null
        (cachedOutcome.bytes.isNotEmpty()) shouldBe true
        runtime.runCalls shouldBe 1
    }

    @Test
    fun `argbToDirectRgbaBuffer writes tightly packed RGBA8 bytes in LITTLE_ENDIAN direct ByteBuffer`() {
        val sample = intArrayOf(
            (0x7F shl 24) or (0x12 shl 16) or (0x34 shl 8) or 0x56,
            (0xFF shl 24) or (0xD9 shl 16) or (0x3A shl 8) or 0x1E,
        )
        val buf = JaNaiPageUpscaler.argbToDirectRgbaBuffer(sample)
        buf.isDirect shouldBe true
        buf.order() shouldBe ByteOrder.LITTLE_ENDIAN
        buf.position() shouldBe 0
        buf.remaining() shouldBe 8

        val bytes = ByteArray(8)
        buf.get(bytes)
        bytes shouldBe byteArrayOf(
            0x12.toByte(), 0x34.toByte(), 0x56.toByte(), 0x7F.toByte(),
            0xD9.toByte(), 0x3A.toByte(), 0x1E.toByte(), 0xFF.toByte(),
        )
    }

    @Test
    fun `direct RGBA path is byte-identical to real lossless PNG encode-decode round-trip and preserves passthrough`() {
        val width = 320
        val height = 480
        val srcPixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            val r = (x * 5 + y * 3) and 0xFF
            val g = (x * 11 + y * 7 + 40) and 0xFF
            val b = ((x xor y) * 13 + 17) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        fun encodeRealPng(pixels: IntArray, w: Int, h: Int): ByteArray {
            val img = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            img.setRGB(0, 0, w, h, pixels, 0, w)
            val out = ByteArrayOutputStream()
            javax.imageio.ImageIO.write(img, "png", out)
            return out.toByteArray()
        }

        fun decodeRealPngToRgbaBytes(pngBytes: ByteArray): ByteArray {
            val img = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(pngBytes))
            val argb = IntArray(img.width * img.height)
            img.getRGB(0, 0, img.width, img.height, argb, 0, img.width)
            val buf = JaNaiPageUpscaler.argbToDirectRgbaBuffer(argb)
            val rgba = ByteArray(buf.remaining())
            buf.get(rgba)
            return rgba
        }

        val inputPng = encodeRealPng(srcPixels, width, height)
        val modelDir = File(tempDir, "png-equiv-models").apply { mkdirs() }
        val cacheDir = File(tempDir, "png-equiv-cache")
        val cache = JaNaiUpscaledPageCache(cacheDir, maxSizeBytes = 32L * 1024L * 1024L)
        val encodeCalls = AtomicInteger(0)
        val realCodec = object : JaNaiBitmapCodec {
            override fun decodeBounds(rawBytes: ByteArray): JaNaiImageBounds {
                val img = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(rawBytes))
                return JaNaiImageBounds(img.width, img.height)
            }

            override fun decodeRgba(rawBytes: ByteArray): JaNaiDecodedRgba {
                val img = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(rawBytes))
                val argb = IntArray(img.width * img.height)
                img.getRGB(0, 0, img.width, img.height, argb, 0, img.width)
                return JaNaiDecodedRgba(img.width, img.height, argb)
            }

            override fun encodePng(pixels: IntArray, width: Int, height: Int): ByteArray {
                encodeCalls.incrementAndGet()
                return encodeRealPng(pixels, width, height)
            }
        }

        val runtime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val upscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = cache,
            coordinator = null,
            bitmapCodec = realCodec,
            ortRuntime = runtime,
        )

        // Before path: synchronous PNG encode + PNG decode round-trip
        val legacyStartNs = System.nanoTime()
        val legacyOutcome = upscaler.maybeUpscaleBytes(
            pageIdentity = null,
            rawBytes = inputPng,
            budget = constrainedBudget,
            sourceHint = JaNaiSourceMetadataHint(width = width, height = height),
            skipSynchronousPngEncode = false,
        ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        val legacyRgbaBytes = decodeRealPngToRgbaBytes(legacyOutcome.bytes)
        val legacyRoundTripMs = (System.nanoTime() - legacyStartNs) / 1_000_000.0
        encodeCalls.get() shouldBe 1

        // After path (production WebGpuViewer path): direct RGBA handoff + async disk cache
        val identity = JaNaiPageIdentity(sourceId = 9L, mangaId = 42L, chapterKey = "id:99", pageIndex = 0)
        val directStartNs = System.nanoTime()
        val directOutcome = upscaler.maybeUpscaleBytes(
            pageIdentity = identity,
            rawBytes = inputPng,
            budget = constrainedBudget,
            sourceHint = JaNaiSourceMetadataHint(width = width, height = height),
            skipSynchronousPngEncode = true,
        ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        val directBuf = JaNaiPageUpscaler.argbToDirectRgbaBuffer(directOutcome.rgbaPixels!!)
        val directRgbaBytes = ByteArray(directBuf.remaining())
        directBuf.get(directRgbaBytes)
        val directPathMs = (System.nanoTime() - directStartNs) / 1_000_000.0

        directOutcome.outputWidth shouldBe width * 2
        directOutcome.outputHeight shouldBe height * 2
        directOutcome.variant shouldBe legacyOutcome.variant
        directOutcome.tileCount shouldBe legacyOutcome.tileCount
        directRgbaBytes.size shouldBe (width * 2 * height * 2 * 4)
        directRgbaBytes.contentEquals(legacyRgbaBytes) shouldBe true

        // Async disk cache persists valid lossless PNG matching the exact same RGBA8 bytes
        kotlinx.coroutines.runBlocking { upscaler.awaitPendingCacheWritesForTest() }
        val cachedHit = upscaler.maybeUpscaleBytes(
            pageIdentity = identity,
            rawBytes = inputPng,
            budget = constrainedBudget,
            sourceHint = JaNaiSourceMetadataHint(width = width, height = height),
            skipSynchronousPngEncode = true,
        ).shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        cachedHit.fromCache shouldBe true
        decodeRealPngToRgbaBytes(cachedHit.bytes).contentEquals(legacyRgbaBytes) shouldBe true

        // Non-Upscaled fallback remains byte-identical passthrough
        val animatedPng = buildMinimalPng(includeActl = true, includeCicpPq = false)
        val passthrough = upscaler.maybeUpscaleStream(
            pageIdentity = null,
            input = java.io.ByteArrayInputStream(animatedPng),
            budget = constrainedBudget,
        )
        passthrough.outcome.shouldBeInstanceOf<JaNaiUpscaleOutcome.Skipped>()
        passthrough.stream.readBytes().contentEquals(animatedPng) shouldBe true

        println(
            "JANAI_PNG_ROUNDTRIP_BENCH (JVM x86_64 ${width * 2}x${height * 2}): " +
                "legacy_png_roundtrip=${"%.2f".format(legacyRoundTripMs)}ms vs " +
                "direct_rgba=${"%.2f".format(directPathMs)}ms (0 byte diff across ${directRgbaBytes.size} bytes)",
        )
    }

    @Test
    fun `missing weights pre-check and bounds check prevent unnecessary decoding and call order recycles before ORT`() {
        val emptyDir = File(tempDir, "no-weights").apply { mkdirs() }
        val noModelCodec = CountingStubCodec()
        val noModelRuntime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val noModelUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(emptyDir, installedVariants = emptySet()),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = noModelCodec,
            ortRuntime = noModelRuntime,
        )

        noModelUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.MissingWeights(variant = null)
        noModelCodec.decodeBoundsCalls shouldBe 0
        noModelCodec.decodeRgbaCalls shouldBe 0
        noModelRuntime.sessionsCreated shouldBe 0

        // Color model installed, B&W page needs MANGA_1200P -> MissingWeights(MANGA_1200P) before ORT
        val colorOnlyDir = File(tempDir, "color-only").apply { mkdirs() }
        val bwPixels = IntArray(64 * 64) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }
        val bwCodec = FakeBitmapCodec(64, 64, bwPixels)
        val bwRuntime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val colorOnlyUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(colorOnlyDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = bwCodec,
            ortRuntime = bwRuntime,
        )
        colorOnlyUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.MissingWeights(JaNaiModelVariant.MANGA_1200P)
        bwRuntime.sessionsCreated shouldBe 0

        // High-res bounds check stops before decodeRgba
        val hiResCodec = FakeBitmapCodec(1200, 1600, IntArray(1))
        val hiResUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(colorOnlyDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = hiResCodec,
            ortRuntime = bwRuntime,
        )
        hiResUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget) shouldBe
            JaNaiUpscaleOutcome.Skipped(JaNaiUpscaleSkipReason.ALREADY_HIGH_RES)
        hiResCodec.decodeBoundsCalls shouldBe 1
        hiResCodec.decodeRgbaCalls shouldBe 0

        // Verify decodeRgba completes before createSession and session.run
        val eventLog = mutableListOf<String>()
        val orderedCodec = FakeBitmapCodec(
            width = 32,
            height = 32,
            pixels = IntArray(32 * 32) { (0xFF shl 24) or (210 shl 16) },
            onDecodeRgba = { eventLog += "decodeRgba_and_recycle" },
            onEncodePng = { eventLog += "encodePng" },
        )
        val orderedRuntime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = Nearest2xVerifier(false),
            onCreateSession = { eventLog += "createSession" },
            onRun = { eventLog += "sessionRun" },
        )
        val orderedUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(colorOnlyDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = orderedCodec,
            ortRuntime = orderedRuntime,
        )
        orderedUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget)
            .shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        eventLog shouldContainExactly listOf(
            "decodeRgba_and_recycle",
            "createSession",
            "sessionRun",
            "encodePng",
        )
    }

    @Test
    fun `cooperative cancellation mid-tile and mid-run calls RunOptions setTerminate and avoids UAF`() {
        val modelDir = File(tempDir, "cancel").apply { mkdirs() }
        val codec = FakeBitmapCodec(
            width = 520,
            height = 520,
            pixels = IntArray(520 * 520) { (0xFF shl 24) or (210 shl 16) },
        )

        // Pre-cancelled before start
        val preCancelRuntime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val preCancelUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = preCancelRuntime,
        )
        preCancelUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget, isCancelled = { true }) shouldBe
            JaNaiUpscaleOutcome.Cancelled
        preCancelRuntime.sessionsCreated shouldBe 0
        codec.decodeRgbaCalls shouldBe 0

        // Flip cancel after tile 1
        val cancelFlag = AtomicBoolean(false)
        val tileCounter = AtomicInteger(0)
        val betweenTileRuntime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = Nearest2xVerifier(false),
            onRun = {
                if (tileCounter.incrementAndGet() == 1) {
                    cancelFlag.set(true)
                }
            },
        )
        val betweenTileUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = betweenTileRuntime,
        )
        betweenTileUpscaler.maybeUpscaleBytes(
            null,
            VALID_PNG_BYTES,
            constrainedBudget,
            isCancelled = { cancelFlag.get() },
        ) shouldBe JaNaiUpscaleOutcome.Cancelled
        betweenTileRuntime.runCalls shouldBe 1
        betweenTileRuntime.lastRunOptions?.terminated shouldBe true
        betweenTileRuntime.lastRunOptions?.closed shouldBe true

        // Mid-run viewerToken.close() while worker blocks inside session.run():
        // terminates RunOptions immediately without closing active OrtSession prematurely,
        // and worker closes the retired session cleanly upon exit.
        val insideRun = CountDownLatch(1)
        val allowRunExit = CountDownLatch(1)
        val blockingRuntime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = Nearest2xVerifier(false),
            onRun = {
                insideRun.countDown()
                allowRunExit.await(3, TimeUnit.SECONDS)
            },
        )
        val blockingUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = blockingRuntime,
        )
        val token = blockingUpscaler.acquireViewer()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val outcomeFuture = executor.submit<JaNaiUpscaleOutcome> {
                blockingUpscaler.maybeUpscaleBytes(
                    pageIdentity = null,
                    rawBytes = VALID_PNG_BYTES,
                    budget = constrainedBudget,
                    viewerToken = token,
                )
            }
            insideRun.await(2, TimeUnit.SECONDS) shouldBe true

            // Closing viewer token from caller thread must NOT block and must NOT close active session mid-run!
            token.close()
            blockingRuntime.lastRunOptions?.terminated shouldBe true
            blockingRuntime.closedSessionsCount shouldBe 0

            allowRunExit.countDown()
            val outcome = outcomeFuture.get(2, TimeUnit.SECONDS)
            outcome shouldBe JaNaiUpscaleOutcome.Cancelled
            blockingRuntime.closedSessionsCount shouldBe 1
            blockingRuntime.lastRunOptions?.closed shouldBe true
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `OOM and runtime errors release cleanly and refcounted viewers plus waitForActiveRuns drain sessions`() {
        val modelDir = File(tempDir, "oom-and-refcount").apply { mkdirs() }
        val codec = FakeBitmapCodec(
            width = 64,
            height = 64,
            pixels = IntArray(64 * 64) { (0xFF shl 24) or (200 shl 16) },
        )

        // OOM guard
        val oomRuntime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = Nearest2xVerifier(false),
            onRun = { throw OutOfMemoryError("simulated OOM") },
        )
        val oomUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = oomRuntime,
        )
        val oomOutcome = oomUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget)
            .shouldBeInstanceOf<JaNaiUpscaleOutcome.Failed>()
        oomOutcome.isOutOfMemory shouldBe true
        oomRuntime.closedSessionsCount shouldBe 1
        oomRuntime.lastRunOptions?.closed shouldBe true

        // Generic runtime error guard
        val errRuntime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = Nearest2xVerifier(false),
            onRun = { throw IllegalStateException("onnx error") },
        )
        val errUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = errRuntime,
        )
        val errOutcome = errUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget)
            .shouldBeInstanceOf<JaNaiUpscaleOutcome.Failed>()
        errOutcome.isOutOfMemory shouldBe false
        errRuntime.lastRunOptions?.closed shouldBe true

        // Refcounted viewer tokens: closing 1 of 2 keeps session alive; closing 2nd releases it
        val refRuntime = FakeOrtRuntime(OnnxJavaType.FLOAT16, OnnxJavaType.FLOAT16, Nearest2xVerifier(false))
        val refUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = refUpscalerRuntime(refRuntime),
        )
        val token1 = refUpscaler.acquireViewer()
        val token2 = refUpscaler.acquireViewer()
        refUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget, viewerToken = token1)
            .shouldBeInstanceOf<JaNaiUpscaleOutcome.Upscaled>()
        refRuntime.sessionsCreated shouldBe 1
        token1.close()
        refRuntime.closedSessionsCount shouldBe 0
        token2.close()
        refRuntime.closedSessionsCount shouldBe 1

        // release(waitForActiveRuns = true) waits until in-flight session.run finishes & closes session
        val inside = CountDownLatch(1)
        val drainRuntime = FakeOrtRuntime(
            inputType = OnnxJavaType.FLOAT16,
            outputType = OnnxJavaType.FLOAT16,
            tileVerifier = Nearest2xVerifier(false),
            onRun = {
                inside.countDown()
                Thread.sleep(150L)
            },
        )
        val drainUpscaler = JaNaiPageUpscaler(
            modelLookup = FakeModelLookup(modelDir, setOf(JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE)),
            upscaledPageCache = null,
            coordinator = null,
            bitmapCodec = codec,
            ortRuntime = drainRuntime,
        )
        val pool = Executors.newSingleThreadExecutor()
        try {
            val workerFuture = pool.submit<JaNaiUpscaleOutcome> {
                drainUpscaler.maybeUpscaleBytes(null, VALID_PNG_BYTES, constrainedBudget)
            }
            inside.await(2, TimeUnit.SECONDS) shouldBe true
            drainUpscaler.release(waitForActiveRuns = true)
            drainRuntime.closedSessionsCount shouldBe 1
            workerFuture.get(2, TimeUnit.SECONDS) shouldBe JaNaiUpscaleOutcome.Cancelled
        } finally {
            pool.shutdownNow()
        }
    }

    private fun refUpscalerRuntime(delegate: FakeOrtRuntime): JaNaiOrtRuntime = delegate

    // -------------------------------------------------------------------------
    // Helpers & Fakes
    // -------------------------------------------------------------------------

    private fun expectedNearest2x(srcPixels: IntArray, width: Int, height: Int): IntArray {
        val outW = width * 2
        val outH = height * 2
        val out = IntArray(outW * outH)
        for (y in 0 until outH) {
            val srcY = y / 2
            val srcRow = srcY * width
            val dstRow = y * outW
            for (x in 0 until outW) {
                val pixel = srcPixels[srcRow + (x / 2)] or (0xFF shl 24)
                out[dstRow + x] = pixel
            }
        }
        return out
    }

    private class FakeModelLookup(
        private val dir: File,
        private val installedVariants: Set<JaNaiModelVariant>,
    ) : JaNaiModelLookup {
        private val files = JaNaiModelVariant.entries.associateWith { variant ->
            File(dir, variant.fileName).also { file ->
                if (variant in installedVariants && !file.exists()) {
                    file.writeBytes(byteArrayOf(1, 2, 3, 4))
                }
            }
        }

        override fun hasAnyInstalledModel(): Boolean = installedVariants.isNotEmpty()
        override fun isModelInstalled(variant: JaNaiModelVariant): Boolean = variant in installedVariants
        override fun modelFileFor(variant: JaNaiModelVariant): File = files.getValue(variant)
    }

    private open class CountingStubCodec : JaNaiBitmapCodec {
        var decodeBoundsCalls = 0
        var decodeRgbaCalls = 0
        var lastEncodedPixels: IntArray? = null
        var lastEncodedWidth = -1
        var lastEncodedHeight = -1

        override fun decodeBounds(rawBytes: ByteArray): JaNaiImageBounds? {
            decodeBoundsCalls++
            return null
        }

        override fun decodeRgba(rawBytes: ByteArray): JaNaiDecodedRgba? {
            decodeRgbaCalls++
            return null
        }

        override fun encodePng(pixels: IntArray, width: Int, height: Int): ByteArray {
            lastEncodedPixels = pixels
            lastEncodedWidth = width
            lastEncodedHeight = height
            return "PNG:$width:$height:${pixels.contentHashCode()}".encodeToByteArray()
        }
    }

    private class FakeBitmapCodec(
        private val width: Int,
        private val height: Int,
        private val pixels: IntArray,
        private val onDecodeRgba: (() -> Unit)? = null,
        private val onEncodePng: (() -> Unit)? = null,
    ) : CountingStubCodec() {
        override fun decodeBounds(rawBytes: ByteArray): JaNaiImageBounds {
            decodeBoundsCalls++
            return JaNaiImageBounds(width, height)
        }

        override fun decodeRgba(rawBytes: ByteArray): JaNaiDecodedRgba {
            decodeRgbaCalls++
            onDecodeRgba?.invoke()
            return JaNaiDecodedRgba(width, height, pixels)
        }

        override fun encodePng(pixels: IntArray, width: Int, height: Int): ByteArray {
            onEncodePng?.invoke()
            return super.encodePng(pixels, width, height)
        }
    }

    private class FakeDynamicCodec(
        private val boundsQueue: ArrayDeque<JaNaiImageBounds>,
        private val decodedQueue: ArrayDeque<JaNaiDecodedRgba>,
    ) : CountingStubCodec() {
        override fun decodeBounds(rawBytes: ByteArray): JaNaiImageBounds {
            decodeBoundsCalls++
            if (boundsQueue.isNotEmpty()) return boundsQueue.removeFirst()
            val next = decodedQueue.first()
            return JaNaiImageBounds(next.width, next.height)
        }

        override fun decodeRgba(rawBytes: ByteArray): JaNaiDecodedRgba {
            decodeRgbaCalls++
            return decodedQueue.removeFirst()
        }
    }

    private class RecordingSessionOptions(
        private val throwOnQnn: Boolean = false,
    ) : JaNaiClosableSessionOptions {
        var optimizationAllSet = false
        var sequentialSet = false
        var intraOpThreads = -1
        var interOpThreads = -1
        var memoryPattern = false
        var cpuArenaEnabled = false
        var nnapiCalls = 0
        val xnnpackCalls = mutableListOf<Map<String, String>>()
        val qnnCalls = mutableListOf<Map<String, String>>()
        val configEntries = mutableMapOf<String, String>()
        var closed = false

        override fun setOptimizationAll() {
            optimizationAllSet = true
        }

        override fun setExecutionSequential() {
            sequentialSet = true
        }

        override fun setIntraOpNumThreads(threads: Int) {
            intraOpThreads = threads
        }

        override fun setInterOpNumThreads(threads: Int) {
            interOpThreads = threads
        }

        override fun setMemoryPatternOptimization(enabled: Boolean) {
            memoryPattern = enabled
        }

        override fun setCpuArenaAllocator(enabled: Boolean) {
            cpuArenaEnabled = enabled
        }

        override fun addConfigEntry(key: String, value: String) {
            configEntries[key] = value
        }

        override fun addXnnpack(options: Map<String, String>) {
            xnnpackCalls += options
        }

        override fun addNnapi(flags: EnumSet<NNAPIFlags>) {
            nnapiCalls++
        }

        override fun addQnn(options: Map<String, String>) {
            qnnCalls += options
            if (throwOnQnn) throw OrtException("QNN init failed")
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeRunOptions : JaNaiOrtRunOptions {
        @Volatile
        var terminated = false

        @Volatile
        var closed = false

        override fun setTerminate(terminate: Boolean) {
            terminated = terminate
        }

        override fun close() {
            closed = true
        }
    }

    private class Nearest2xVerifier(
        private val injectMarginSentinels: Boolean,
        private val expectedTiles: List<ExpectedTile> = emptyList(),
        private val onTileObserved: ((paddedW: Int, paddedH: Int) -> Unit)? = null,
    ) {
        private val tileIndex = AtomicInteger(0)

        fun executeFloat16(
            input: ShortBuffer,
            shape: LongArray,
            outputType: OnnxJavaType,
        ): JaNaiOutputTensorData {
            val paddedH = shape[2].toInt()
            val paddedW = shape[3].toInt()
            onTileObserved?.invoke(paddedW, paddedH)
            val expectedTile = expectedTiles.getOrNull(tileIndex.getAndIncrement())
            val plane = paddedW * paddedH
            val outW = paddedW * 2
            val outH = paddedH * 2
            val outPlane = outW * outH
            val base = input.position()

            if (expectedTile != null) {
                paddedW shouldBe expectedTile.paddedW
                paddedH shouldBe expectedTile.paddedH
                // Verify input edge-replication in padded columns and rows
                for (py in 0 until paddedH) {
                    val repY = kotlin.math.min(py, expectedTile.tileH - 1)
                    for (px in 0 until paddedW) {
                        val repX = kotlin.math.min(px, expectedTile.tileW - 1)
                        if (px >= expectedTile.tileW || py >= expectedTile.tileH) {
                            val padIdx = base + py * paddedW + px
                            val srcIdx = base + repY * paddedW + repX
                            input.get(padIdx) shouldBe input.get(srcIdx)
                            input.get(plane + padIdx) shouldBe input.get(plane + srcIdx)
                            input.get(plane * 2 + padIdx) shouldBe input.get(plane * 2 + srcIdx)
                        }
                    }
                }
            }

            return if (outputType == OnnxJavaType.FLOAT16) {
                val outBuf = ShortBuffer.allocate(3 * outPlane)
                val fp16One = Fp16Conversions.floatToFp16(1f)
                val fp16Zero = Fp16Conversions.floatToFp16(0f)
                for (oy in 0 until outH) {
                    val iy = oy / 2
                    for (ox in 0 until outW) {
                        val ix = ox / 2
                        val inIdx = base + iy * paddedW + ix
                        val outIdx = oy * outW + ox
                        val isOutsideValidCrop = injectMarginSentinels && expectedTile != null && (
                            ox < expectedTile.validLeft ||
                                ox >= expectedTile.validRight ||
                                oy < expectedTile.validTop ||
                                oy >= expectedTile.validBottom
                            )
                        if (isOutsideValidCrop) {
                            // Inject bright magenta (R=1, G=0, B=1) in BOTH overlap border & padded margin
                            outBuf.put(outIdx, fp16One)
                            outBuf.put(outPlane + outIdx, fp16Zero)
                            outBuf.put(outPlane * 2 + outIdx, fp16One)
                        } else {
                            outBuf.put(outIdx, input.get(inIdx))
                            outBuf.put(outPlane + outIdx, input.get(plane + inIdx))
                            outBuf.put(outPlane * 2 + outIdx, input.get(plane * 2 + inIdx))
                        }
                    }
                }
                JaNaiOutputTensorData.Float16(outBuf, longArrayOf(1L, 3L, outH.toLong(), outW.toLong()))
            } else {
                val outBuf = FloatBuffer.allocate(3 * outPlane)
                for (oy in 0 until outH) {
                    val iy = oy / 2
                    for (ox in 0 until outW) {
                        val ix = ox / 2
                        val inIdx = base + iy * paddedW + ix
                        val outIdx = oy * outW + ox
                        outBuf.put(outIdx, Fp16Conversions.fp16ToFloat(input.get(inIdx)))
                        outBuf.put(outPlane + outIdx, Fp16Conversions.fp16ToFloat(input.get(plane + inIdx)))
                        outBuf.put(outPlane * 2 + outIdx, Fp16Conversions.fp16ToFloat(input.get(plane * 2 + inIdx)))
                    }
                }
                JaNaiOutputTensorData.Float32(outBuf, longArrayOf(1L, 3L, outH.toLong(), outW.toLong()))
            }
        }

        fun executeFloat32(
            input: FloatBuffer,
            shape: LongArray,
            outputType: OnnxJavaType,
        ): JaNaiOutputTensorData {
            val paddedH = shape[2].toInt()
            val paddedW = shape[3].toInt()
            onTileObserved?.invoke(paddedW, paddedH)
            val plane = paddedW * paddedH
            val outW = paddedW * 2
            val outH = paddedH * 2
            val outPlane = outW * outH
            val base = input.position()

            return if (outputType == OnnxJavaType.FLOAT16) {
                val outBuf = ShortBuffer.allocate(3 * outPlane)
                for (oy in 0 until outH) {
                    val iy = oy / 2
                    for (ox in 0 until outW) {
                        val ix = ox / 2
                        val inIdx = base + iy * paddedW + ix
                        val outIdx = oy * outW + ox
                        outBuf.put(outIdx, Fp16Conversions.floatToFp16(input.get(inIdx)))
                        outBuf.put(outPlane + outIdx, Fp16Conversions.floatToFp16(input.get(plane + inIdx)))
                        outBuf.put(outPlane * 2 + outIdx, Fp16Conversions.floatToFp16(input.get(plane * 2 + inIdx)))
                    }
                }
                JaNaiOutputTensorData.Float16(outBuf, longArrayOf(1L, 3L, outH.toLong(), outW.toLong()))
            } else {
                val outBuf = FloatBuffer.allocate(3 * outPlane)
                for (oy in 0 until outH) {
                    val iy = oy / 2
                    for (ox in 0 until outW) {
                        val ix = ox / 2
                        val inIdx = base + iy * paddedW + ix
                        val outIdx = oy * outW + ox
                        outBuf.put(outIdx, input.get(inIdx))
                        outBuf.put(outPlane + outIdx, input.get(plane + inIdx))
                        outBuf.put(outPlane * 2 + outIdx, input.get(plane * 2 + inIdx))
                    }
                }
                JaNaiOutputTensorData.Float32(outBuf, longArrayOf(1L, 3L, outH.toLong(), outW.toLong()))
            }
        }
    }

    private class FakeOrtRuntime(
        private val inputType: OnnxJavaType,
        private val outputType: OnnxJavaType,
        private val tileVerifier: Nearest2xVerifier,
        private val onCreateSession: (() -> Unit)? = null,
        private val onRun: (() -> Unit)? = null,
    ) : JaNaiOrtRuntime {

        @Volatile
        var sessionsCreated = 0

        @Volatile
        var closedSessionsCount = 0

        @Volatile
        var runCalls = 0

        @Volatile
        var recordedInputBufferIsDirect = false

        @Volatile
        var lastRunOptions: FakeRunOptions? = null

        override fun createRunOptions(): JaNaiOrtRunOptions = FakeRunOptions().also { lastRunOptions = it }

        override fun createSession(
            modelFile: File,
            variant: JaNaiModelVariant,
            budget: DevicePerformanceBudget,
        ): JaNaiOrtSessionHandle {
            onCreateSession?.invoke()
            sessionsCreated++
            return object : JaNaiOrtSessionHandle {
                override val inputMeta = JaNaiTensorMeta("input", inputType)
                override val outputMeta = JaNaiTensorMeta("output", outputType)

                override fun runFloat16(
                    inputName: String,
                    inputBuffer: ShortBuffer,
                    shape: LongArray,
                    runOptions: JaNaiOrtRunOptions,
                    consumer: (JaNaiOutputTensorData) -> Unit,
                ) {
                    recordedInputBufferIsDirect = inputBuffer.isDirect
                    runCalls++
                    onRun?.invoke()
                    consumer(tileVerifier.executeFloat16(inputBuffer, shape, outputType))
                }

                override fun runFloat32(
                    inputName: String,
                    inputBuffer: FloatBuffer,
                    shape: LongArray,
                    runOptions: JaNaiOrtRunOptions,
                    consumer: (JaNaiOutputTensorData) -> Unit,
                ) {
                    recordedInputBufferIsDirect = inputBuffer.isDirect
                    runCalls++
                    onRun?.invoke()
                    consumer(tileVerifier.executeFloat32(inputBuffer, shape, outputType))
                }

                override fun close() {
                    closedSessionsCount++
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Minimal binary container fixtures for pure-JVM JaNaiImageFormatGuard tests
    // -------------------------------------------------------------------------

    private fun buildMinimalPng(includeActl: Boolean, includeCicpPq: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        writePngChunk(out, "IHDR", ByteArray(13))
        if (includeActl) {
            writePngChunk(out, "acTL", ByteArray(8))
        }
        if (includeCicpPq) {
            writePngChunk(out, "cICP", byteArrayOf(9, 16, 0, 1))
        }
        writePngChunk(out, "IDAT", byteArrayOf(0x78, 0x9C.toByte(), 0x03, 0x00))
        writePngChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val header = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array()
        out.write(header)
        out.write(type.encodeToByteArray())
        out.write(data)
        out.write(ByteArray(4)) // dummy CRC
    }

    private fun buildAnimatedWebp(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".encodeToByteArray())
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(22).array())
        out.write("WEBP".encodeToByteArray())
        out.write("VP8X".encodeToByteArray())
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(10).array())
        val vp8x = ByteArray(10)
        vp8x[0] = 0x02 // ANIM bit
        out.write(vp8x)
        return out.toByteArray()
    }

    private fun buildHdrXmpJpeg(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        val xmpPayload = "<x:xmpmeta><hdrgm:Version>1.0</hdrgm:Version></x:xmpmeta>".encodeToByteArray()
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte()))
        val len = xmpPayload.size + 2
        out.write(byteArrayOf(((len ushr 8) and 0xFF).toByte(), (len and 0xFF).toByte()))
        out.write(xmpPayload)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun buildPqAvif(): ByteArray {
        val ftypPayload = "avif\u0000\u0000\u0000\u0000avifmif1".encodeToByteArray()
        val colrPayload = ByteBuffer.allocate(11).order(ByteOrder.BIG_ENDIAN)
            .put("nclx".encodeToByteArray())
            .putShort(9) // BT.2020
            .putShort(16) // SMPTE ST 2084 (PQ)
            .putShort(9)
            .put(1)
            .array()
        val colrBox = wrapIsoBox("colr", colrPayload)
        val ipcoBox = wrapIsoBox("ipco", colrBox)
        val iprpBox = wrapIsoBox("iprp", ipcoBox)
        val metaHeader = ByteArray(4) + iprpBox
        val metaBox = wrapIsoBox("meta", metaHeader)
        return wrapIsoBox("ftyp", ftypPayload) + metaBox
    }

    private fun wrapIsoBox(type: String, payload: ByteArray): ByteArray {
        val totalSize = 8 + payload.size
        return ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
            .putInt(totalSize)
            .put(type.encodeToByteArray())
            .put(payload)
            .array()
    }

    companion object {
        private val VALID_PNG_BYTES = byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
            0x00,
            0x00,
            0x00,
            0x0D,
            0x49,
            0x48,
            0x44,
            0x52,
        )
    }
}
