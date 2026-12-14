package ca.mpreg.webgpuviewer.viewer

import android.util.Log
import androidx.webgpu.BlendFactor
import androidx.webgpu.BlendOperation
import androidx.webgpu.BufferUsage
import androidx.webgpu.FilterMode
import androidx.webgpu.GPUBindGroupDescriptor
import androidx.webgpu.GPUBindGroupEntry
import androidx.webgpu.GPUBlendComponent
import androidx.webgpu.GPUBlendState
import androidx.webgpu.GPUBufferDescriptor
import androidx.webgpu.GPUColor
import androidx.webgpu.GPUColorTargetState
import androidx.webgpu.GPUCommandEncoder
import androidx.webgpu.GPUDevice
import androidx.webgpu.GPUExtent3D
import androidx.webgpu.GPUFragmentState
import androidx.webgpu.GPUPrimitiveState
import androidx.webgpu.GPURenderPassColorAttachment
import androidx.webgpu.GPURenderPassDescriptor
import androidx.webgpu.GPURenderPassEncoder
import androidx.webgpu.GPURenderPipelineDescriptor
import androidx.webgpu.GPUSamplerDescriptor
import androidx.webgpu.GPUShaderModuleDescriptor
import androidx.webgpu.GPUShaderSourceWGSL
import androidx.webgpu.GPUTexelCopyBufferLayout
import androidx.webgpu.GPUTexelCopyTextureInfo
import androidx.webgpu.GPUTexture
import androidx.webgpu.GPUTextureDescriptor
import androidx.webgpu.GPUTextureView
import androidx.webgpu.GPUVertexState
import androidx.webgpu.LoadOp
import androidx.webgpu.PrimitiveTopology.Companion.TriangleList
import androidx.webgpu.StoreOp
import androidx.webgpu.TextureFormat
import androidx.webgpu.TextureUsage
import ca.mpreg.webgpuviewer.draw.Draw
import ca.mpreg.webgpuviewer.draw.rect
import ca.mpreg.webgpuviewer.renderer.FormatKeyed
import ca.mpreg.webgpuviewer.renderer.Hdr
import ca.mpreg.webgpuviewer.renderer.Image
import ca.mpreg.webgpuviewer.renderer.InkMap
import ca.mpreg.webgpuviewer.renderer.RenderPage
import ca.mpreg.webgpuviewer.renderer.UpscalerArtCnn
import ca.mpreg.webgpuviewer.renderer.WebGpuRenderer
import ca.mpreg.webgpuviewer.renderer.destroyAndRelease
import ca.mpreg.webgpuviewer.renderer.endAndRelease
import ca.mpreg.webgpuviewer.renderer.groupLayout
import ca.mpreg.webgpuviewer.renderer.setTransientBindGroup
import ca.mpreg.webgpuviewer.renderer.submitAndRelease
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A speech bubble lifted off the page and shown enlarged over it, the way Google Play Books does -
 * see [ImageViewerState.showBubble]. Everything a frame needs, fixed when the bubble is found.
 */
internal class BubbleOverlay(
    /** The page it was found on - it only draws over that page, at rest. */
    val page: ImagePage.ImageSingle,
    /** Exact constituent image and normalized ROI that supplied the mask. */
    val sourceImage: Image,
    val sourceRect: FloatArray,
    /** The bubble's shape: [maskWidth] x [maskHeight], 255 inside, over [rect]. */
    val mask: ByteArray,
    val maskWidth: Int,
    val maskHeight: Int,
    /** The bubble's bounds on screen, normalised (x1, y1, x2, y2). */
    val rect: FloatArray,
    /** Where it opens to: its centre on screen, and how much larger it gets. */
    val targetX: Float,
    val targetY: Float,
    val zoom: Float,
    /** Screen pixels per image pixel at rest - how much detail the scan has to give. */
    val screenPerImagePixel: Float,
) {
    val centerX: Float get() = (rect[0] + rect[2]) * 0.5f
    val centerY: Float get() = (rect[1] + rect[3]) * 0.5f

    /** 0 closed to 1 open, animated by [ImageViewerState]. */
    @Volatile
    var progress: Float = 0f

    // Render thread only, like everything below.
    private var maskTexture: GPUTexture? = null
    private var maskView: GPUTextureView? = null

    /** Set once [release] has run: a frame captured before it is dropped rather than drawn. */
    var released = false
        private set

    fun maskView(): GPUTextureView {
        maskView?.let { return it }
        val device = WebGpuRenderer.device
        val texture = device.createTexture(
            GPUTextureDescriptor(
                size = GPUExtent3D(maskWidth, maskHeight),
                format = TextureFormat.R8Unorm,
                usage = TextureUsage.TextureBinding or TextureUsage.CopyDst,
            )
        )
        val data = ByteBuffer.allocateDirect(mask.size).order(ByteOrder.nativeOrder())
        data.put(mask).flip()
        device.queue.writeTexture(
            dataLayout = GPUTexelCopyBufferLayout(
                offset = 0L, bytesPerRow = maskWidth, rowsPerImage = maskHeight
            ),
            data = data,
            destination = GPUTexelCopyTextureInfo(texture = texture),
            writeSize = GPUExtent3D(maskWidth, maskHeight),
        )
        maskTexture = texture
        return texture.createView().also { maskView = it }
    }

    /**
     * The bubble's part of the page, enlarged and kept while it is open - see
     * [BubbleZoom.enlarge]. [sourceScale] is its pixels per screen pixel at rest, from the
     * bubble's top-left corner. Only an enlargement that drew real tiles is ever kept here:
     * a background-only attempt leaves this null, so a later frame retries the enlargement.
     */
    var source: GPUTexture? = null
    var sourceView: GPUTextureView? = null
    var sourceScale: Float = 1f

    /** A copy ready to be shown again - a released overlay can't be, so a sequence hands out these. */
    fun fresh(): BubbleOverlay = BubbleOverlay(
        page, sourceImage, sourceRect, mask, maskWidth, maskHeight, rect, targetX, targetY, zoom, screenPerImagePixel
    )

    /** On the render thread. */
    fun release() {
        released = true
        maskView?.close()
        maskTexture?.destroyAndRelease()
        maskView = null
        maskTexture = null
        sourceView?.close()
        source?.destroyAndRelease()
        sourceView = null
        source = null
    }
}

/**
 * The pure maths of [BubbleZoom]'s crop draw, split out so it can be unit-tested off the GPU -
 * the same pattern as [Image.cappedSize].
 */
object BubbleZoomMath {

    /**
     * The offset one axis of the crop draw needs so the bubble's corner lands at the target's
     * inset: renderPage places the page at `page.x + x` in units of the target's own size, so
     * the offset is solved for that size. [restPx] is the bubble's corner in screen pixels
     * along this axis, [screen] the screen's size along it, [pagePos] the page's position
     * along it and [globalOffset] the renderer's global offset along it, [pageScale] the
     * page's scale at rest, [scale] the draw's scale, [side] the target's side, and [inset]
     * where in the target the corner belongs.
     */
    fun cropOffset(
        restPx: Float,
        screen: Int,
        pagePos: Float,
        globalOffset: Float,
        pageScale: Float,
        scale: Float,
        side: Int,
        inset: Int,
    ): Float =
        (inset - scale * restPx - 0.5f * side + 0.5f * scale * screen +
                pageScale * scale * (pagePos + globalOffset) * (screen - side)) / (pageScale * scale * side)

    /**
     * Whether an enlargement that drew [tilesDrawn] tiles may be kept as the bubble's source.
     * Zero tiles means the crop drew the page background only - the blank-bubble defect - so
     * it must never be kept: the draw is retried on a later frame, once the crop region's
     * tiles have arrived.
     */
    fun keepEnlargement(tilesDrawn: Int): Boolean = tilesDrawn > 0

    /** Maps source-image pixels directly to crop pixels, without page/view transforms. */
    data class CropAxis(val origin: Float, val pixelsPerSourcePixel: Float) {
        fun destination(sourcePixel: Float): Float = origin + sourcePixel * pixelsPerSourcePixel
        fun source(destinationPixel: Float): Float = (destinationPixel - origin) / pixelsPerSourcePixel
        fun tileOffset(tileStart: Int, targetSide: Int): Float =
            (origin / pixelsPerSourcePixel + tileStart) / targetSide
    }

    fun sourceCropAxis(
        start: Float,
        end: Float,
        sourceSize: Int,
        extent: Float,
        inset: Int,
    ): CropAxis? {
        if (sourceSize <= 0 || !start.isFinite() || !end.isFinite() ||
            start < 0f || end > 1f || end <= start || !extent.isFinite() || extent <= 0f || inset < 0
        ) return null
        val scale = extent / ((end - start) * sourceSize)
        if (!scale.isFinite() || scale <= 0f) return null
        return CropAxis(inset - start * sourceSize * scale, scale)
    }

    /** Where an enlarged bubble opens: how much larger it gets, and where its centre lands. */
    data class ClampedTransform(val scale: Float, val centerX: Float, val centerY: Float)

    /**
     * A bubble's opening, clamped to the viewport's safe rect: the viewport minus the chrome
     * insets around it - the status bar and cutout above, the navigation bar below, whatever
     * the caller measured, all in the viewport's own pixels. The scale is capped so the
     * enlarged bubble fits the safe rect, and its centre is settled so no part of it leaves
     * the safe rect: settled against the full screen instead, a tall bubble slid under the
     * bottom bar. The bubble's bounds are its rest bounds in viewport pixels, and
     * [targetScale] the zoom it would open at unclamped.
     *
     * Nothing here throws, whatever it is handed. A non-finite or negative inset counts as
     * none; a viewport or bubble without a real size opens the bubble where it sits, at the
     * requested scale; an empty safe rect - chrome claiming the whole viewport - falls back
     * to the viewport's own centre at the scale that fits the viewport, or the requested
     * scale where that is smaller; and on an axis the enlarged bubble fills exactly, where
     * the clamp interval would invert and [Float.coerceIn] throw, the centre is the safe
     * rect's centre.
     */
    fun clampedBubbleTransform(
        viewportWidth: Float,
        viewportHeight: Float,
        insetLeft: Float,
        insetTop: Float,
        insetRight: Float,
        insetBottom: Float,
        bubbleLeft: Float,
        bubbleTop: Float,
        bubbleWidth: Float,
        bubbleHeight: Float,
        targetScale: Float,
    ): ClampedTransform {
        val scale0 = if (targetScale.isFinite() && targetScale > 0f) targetScale else 1f
        val left = if (bubbleLeft.isFinite()) bubbleLeft else 0f
        val top = if (bubbleTop.isFinite()) bubbleTop else 0f
        val centerX = left + bubbleWidth * 0.5f
        val centerY = top + bubbleHeight * 0.5f
        if (!viewportWidth.isFinite() || !viewportHeight.isFinite() ||
            viewportWidth <= 0f || viewportHeight <= 0f ||
            !bubbleWidth.isFinite() || !bubbleHeight.isFinite() || bubbleWidth <= 0f || bubbleHeight <= 0f
        ) {
            return ClampedTransform(scale0, centerX, centerY)
        }
        fun inset(value: Float): Float = if (value.isFinite() && value > 0f) value else 0f
        val safeLeft = inset(insetLeft)
        val safeTop = inset(insetTop)
        val safeRight = viewportWidth - inset(insetRight)
        val safeBottom = viewportHeight - inset(insetBottom)
        if (safeRight <= safeLeft || safeBottom <= safeTop) {
            val fit = min(viewportWidth / bubbleWidth, viewportHeight / bubbleHeight)
            return ClampedTransform(min(scale0, fit), viewportWidth * 0.5f, viewportHeight * 0.5f)
        }
        val scale = min(
            scale0,
            min((safeRight - safeLeft) / bubbleWidth, (safeBottom - safeTop) / bubbleHeight),
        )
        fun settle(center: Float, half: Float, from: Float, to: Float): Float {
            val lo = from + half
            val hi = to - half
            return if (lo > hi) (from + to) * 0.5f else center.coerceIn(lo, hi)
        }
        return ClampedTransform(
            scale,
            settle(centerX, bubbleWidth * scale * 0.5f, safeLeft, safeRight),
            settle(centerY, bubbleHeight * scale * 0.5f, safeTop, safeBottom),
        )
    }
}

internal object BubbleZoom {
    /** How far the bubble grows at most, and at least for it to be worth opening. */
    private const val MAX_ZOOM = 3.2f
    private const val MIN_ZOOM = 1.3f

    /** How much of the screen an open bubble may fill across and down. */
    private const val FIT_WIDTH = 0.9f
    private const val FIT_HEIGHT = 0.62f

    /**
     * The bubble under the tap at ([tapX], [tapY]) - normalised screen coordinates on a
     * [screenWidth] x [screenHeight] surface - or null where there is none to open. Off the GPU
     * thread: it reads only the images' [InkMap]s and the page's placement.
     */
    fun detect(
        page: ImagePage.ImageSingle,
        screenWidth: Int,
        screenHeight: Int,
        tapX: Float,
        tapY: Float,
        /** The reader chrome's height in screen pixels, above and below - see [overlay]. */
        chromeTopPx: Float = 0f,
        chromeBottomPx: Float = 0f,
    ): BubbleOverlay? {
        val hit = imageAt(page, screenWidth, screenHeight, tapX, tapY) ?: return null
        val image = hit.image
        val imageRect = hit.rect
        // In a spread, a bubble cut by the seam is still a bubble: the side's inner edge bounds
        // it instead of disqualifying it.
        val openEdge = when {
            page !is ImagePage.ImageSpread -> NO_EDGE
            hit.offsetX < 0f -> RIGHT_EDGE
            else -> LEFT_EDGE
        }
        val map = image.inkMap ?: return null

        val u = (tapX - imageRect[0]) / (imageRect[2] - imageRect[0])
        val v = (tapY - imageRect[1]) / (imageRect[3] - imageRect[1])
        val found = find(
            map,
            (u * map.width).toInt().coerceIn(0, map.width - 1),
            (v * map.height).toInt().coerceIn(0, map.height - 1),
            openEdge,
        ) ?: return null

        return overlay(page, screenWidth, screenHeight, image, map, imageRect, found, chromeTopPx, chromeBottomPx)
    }

    /**
     * Warms [BubbleDetectionCache] for every ready [InkMap] on [page] off the GPU thread so
     * subsequent taps, panel zooms, and bubble stepping hit cached results with zero stutter.
     */
    fun prewarmPageCache(page: ImagePage.ImageSingle, rightToLeft: Boolean) {
        page.forEachImage { image, offsetX, _ ->
            val map = image.inkMap ?: return@forEachImage
            val openEdge = when {
                page !is ImagePage.ImageSpread -> NO_EDGE
                offsetX < 0f -> RIGHT_EDGE
                else -> LEFT_EDGE
            }
            BubbleDetector.findAllFastFirst(map, openEdge)
            PanelZoom.panelOrder(map, rightToLeft)
        }
    }

    /**
     * Every bubble on [page], in reading order: right to left where [rightToLeft], else left to
     * right, page by page in a spread, panel by panel within a page - see [PanelZoom.panelOrder]
     * - and top to bottom within a panel. For stepping from one bubble to the next.
     */
    fun detectAll(
        page: ImagePage.ImageSingle,
        screenWidth: Int,
        screenHeight: Int,
        rightToLeft: Boolean,
        /** A bubble to place in the order as well - the open one, found by a tap. */
        include: BubbleOverlay? = null,
        /** The reader chrome's height in screen pixels, above and below - see [overlay]. */
        chromeTopPx: Float = 0f,
        chromeBottomPx: Float = 0f,
    ): List<BubbleOverlay> {
        class Placed(val overlay: BubbleOverlay, val panel: Int, val top: Int, val bottom: Int, val centerX: Int)

        val pages = ArrayList<List<Placed>>()
        page.forEachImage { image, offsetX, imageScale ->
            val map = image.inkMap ?: return@forEachImage
            val placeX = (page.x + offsetX / screenWidth + WebGpuRenderer.offsetX) / imageScale -
                    WebGpuRenderer.offsetX
            val placeY = (page.y + WebGpuRenderer.offsetY) / imageScale - WebGpuRenderer.offsetY
            // With the fit's vertical stretch, as forEachPlacedImage places it for the draw:
            // on a Smart-fit page the image stands taller than the scalar placement, and a
            // rect solved without the stretch misplaces every bubble on it.
            val imageRect = image.placement(
                screenWidth, screenHeight, placeX, placeY,
                page.scale * imageScale, page.scale * imageScale * page.homeStretchY,
            )
            val openEdge = when {
                page !is ImagePage.ImageSpread -> NO_EDGE
                offsetX < 0f -> RIGHT_EDGE
                else -> LEFT_EDGE
            }
            val panels = PanelZoom.panelOrder(map, rightToLeft)
            val placed = ArrayList<Placed>()
            for (found in findAll(map, openEdge)) {
                val overlay = overlay(
                    page, screenWidth, screenHeight, image, map, imageRect, found, chromeTopPx, chromeBottomPx
                ) ?: continue
                val cx = found.x0 + found.width / 2
                val cy = found.y0 + found.height / 2
                val panel = panels.indexOfFirst { cx >= it[0] && cx < it[2] && cy >= it[1] && cy < it[3] }
                placed += Placed(overlay, if (panel < 0) panels.size else panel, found.y0, found.y0 + found.height, cx)
            }
            if (include != null && include.centerX >= imageRect[0] && include.centerX < imageRect[2] &&
                include.centerY >= imageRect[1] && include.centerY < imageRect[3] &&
                placed.none { it.overlay.rect.contentEquals(include.rect) }
            ) {
                // Back from screen to map pixels, as the others were placed.
                val sx = map.width / (imageRect[2] - imageRect[0])
                val sy = map.height / (imageRect[3] - imageRect[1])
                val cx = ((include.centerX - imageRect[0]) * sx).toInt()
                val cy = ((include.centerY - imageRect[1]) * sy).toInt()
                val top = ((include.rect[1] - imageRect[1]) * sy).toInt()
                val bottom = ((include.rect[3] - imageRect[1]) * sy).toInt()
                val panel = panels.indexOfFirst { cx >= it[0] && cx < it[2] && cy >= it[1] && cy < it[3] }
                placed += Placed(include, if (panel < 0) panels.size else panel, top, bottom, cx)
            }
            // Within a panel: rows top to bottom, each row in reading direction. Two bubbles
            // share a row when their vertical spans overlap by most of the shorter one.
            placed.sortBy { it.top }
            val rows = ArrayList<MutableList<Placed>>()
            for (p in placed) {
                val row = rows.lastOrNull()
                val last = row?.lastOrNull()
                if (row != null && last != null &&
                    p.top < last.bottom - 0.4f * min(last.bottom - last.top, p.bottom - p.top)
                ) {
                    row += p
                } else {
                    rows += mutableListOf(p)
                }
            }
            for (row in rows) if (rightToLeft) row.sortByDescending { it.centerX } else row.sortBy { it.centerX }
            // A stable sort by panel keeps the row order within each panel.
            pages += rows.flatten().sortedBy { it.panel }
        }
        // forEachImage walks a spread left side first; a right-to-left book reads the right side first.
        if (rightToLeft) pages.reverse()
        return pages.flatten().map { it.overlay }
    }

    /**
     * As [detect]'s tail: the bubble [found] on [image], placed at [imageRect], as an overlay.
     * [chromeTopPx] and [chromeBottomPx] are the reader chrome's height in screen pixels -
     * the status bar above, the navigation bar below, as the window reports them - and the
     * bubble opens inside what they leave: settled against the full screen instead, a tall
     * bubble slid under the bottom bar.
     */
    private fun overlay(
        page: ImagePage.ImageSingle,
        screenWidth: Int,
        screenHeight: Int,
        image: Image,
        map: InkMap,
        imageRect: FloatArray,
        found: Found,
        chromeTopPx: Float,
        chromeBottomPx: Float,
    ): BubbleOverlay? {
        // Map pixels to screen.
        val sx = (imageRect[2] - imageRect[0]) / map.width
        val sy = (imageRect[3] - imageRect[1]) / map.height
        val rect = floatArrayOf(
            imageRect[0] + found.x0 * sx,
            imageRect[1] + found.y0 * sy,
            imageRect[0] + (found.x0 + found.width) * sx,
            imageRect[1] + (found.y0 + found.height) * sy,
        )
        val bubbleWidth = (rect[2] - rect[0]) * screenWidth
        val bubbleHeight = (rect[3] - rect[1]) * screenHeight
        val zoom = min(
            MAX_ZOOM,
            min(FIT_WIDTH * screenWidth / bubbleWidth, FIT_HEIGHT * screenHeight / bubbleHeight),
        )
        if (zoom < MIN_ZOOM) return null

        // Opens where it is, pushed back inside the safe rect the chrome leaves - centred
        // when it takes most of the width. The side insets are the margins the settle here
        // always kept; the top and bottom add the measured chrome, plus a little room past
        // it for the shadow the draw drops below the bubble. Where the chrome shrinks the
        // safe rect enough, the clamp's scale lands under MIN_ZOOM: the bubble still opens,
        // fully on screen, rather than not at all.
        val clamped = BubbleZoomMath.clampedBubbleTransform(
            viewportWidth = screenWidth.toFloat(),
            viewportHeight = screenHeight.toFloat(),
            insetLeft = 0.03f * screenWidth,
            insetTop = chromeTopPx + 0.02f * screenHeight,
            insetRight = 0.03f * screenWidth,
            insetBottom = chromeBottomPx + 0.02f * screenHeight,
            bubbleLeft = rect[0] * screenWidth,
            bubbleTop = rect[1] * screenHeight,
            bubbleWidth = bubbleWidth,
            bubbleHeight = bubbleHeight,
            targetScale = zoom,
        )
        if (!clamped.scale.isFinite() || clamped.scale <= 0f) return null

        return BubbleOverlay(
            screenPerImagePixel = (imageRect[2] - imageRect[0]) * screenWidth / image.width,
            page = page,
            sourceImage = image,
            sourceRect = floatArrayOf(
                found.x0.toFloat() / map.width,
                found.y0.toFloat() / map.height,
                (found.x0 + found.width).toFloat() / map.width,
                (found.y0 + found.height).toFloat() / map.height,
            ),
            mask = found.mask,
            maskWidth = found.width,
            maskHeight = found.height,
            rect = rect,
            targetX = clamped.centerX / screenWidth,
            targetY = clamped.centerY / screenHeight,
            zoom = clamped.scale,
        )
    }

    /**
     * Every bubble on [map], cached per [InkMap] via [BubbleDetector.findAllFastFirst].
     */
    fun findAll(map: InkMap, openEdge: Int = NO_EDGE): List<Found> =
        BubbleDetector.findAllFastFirst(map, openEdge).map { Found(it.x0, it.y0, it.width, it.height, it.mask) }

    /** One of [page]'s images and where it sits on screen - see [imageAt]. */
    class Hit(val image: Image, val rect: FloatArray, val offsetX: Float)

    /**
     * The image of [page] under the tap at ([tapX], [tapY]), normalised screen coordinates on a
     * [screenWidth] x [screenHeight] surface, with its placement there; null off every image.
     */
    fun imageAt(
        page: ImagePage.ImageSingle,
        screenWidth: Int,
        screenHeight: Int,
        tapX: Float,
        tapY: Float,
    ): Hit? {
        var hit: Hit? = null
        page.forEachImage { image, offsetX, imageScale ->
            if (hit != null) return@forEachImage
            // As ImageSingle.forEachPlacedImage, at the page's own transform.
            val placeX = (page.x + offsetX / screenWidth + WebGpuRenderer.offsetX) / imageScale -
                    WebGpuRenderer.offsetX
            val placeY = (page.y + WebGpuRenderer.offsetY) / imageScale - WebGpuRenderer.offsetY
            // With the fit's vertical stretch, as forEachPlacedImage places it for the draw.
            val rect = image.placement(
                screenWidth, screenHeight, placeX, placeY,
                page.scale * imageScale, page.scale * imageScale * page.homeStretchY,
            )
            if (tapX >= rect[0] && tapX < rect[2] && tapY >= rect[1] && tapY < rect[3]) {
                hit = Hit(image, rect, offsetX)
            }
        }
        return hit
    }

    /** A bubble found on an [InkMap]: its bounds there, and its shape within them. */
    class Found(val x0: Int, val y0: Int, val width: Int, val height: Int, val mask: ByteArray)

    /** Which side of the map, if any, a bubble may run off - the seam side of a spread's page. */
    private const val NO_EDGE = BubbleDetector.NO_EDGE
    private const val LEFT_EDGE = BubbleDetector.LEFT_EDGE
    private const val RIGHT_EDGE = BubbleDetector.RIGHT_EDGE

    /**
     * Fast-first bubble detection around map pixel ([x], [y]) with selective polarity-gated
     * local ROI fallback and cached whole-page fast lookup.
     */
    fun find(map: InkMap, x: Int, y: Int, openEdge: Int = NO_EDGE, strict: Boolean = false): Found? =
        BubbleDetector.findFastFirst(map, x, y, openEdge, strict)
            ?.let { Found(it.x0, it.y0, it.width, it.height, it.mask) }

    // Render thread only, from here down.

    private const val UNIFORM_SIZE = 64

    /** How long after the reader opens to warm up - past its first page's decode. */
    private const val WARM_UP_DELAY_MS = 1500L

    /** How long to give ArtCNN's background compile before finishing it in the warm-up. */
    private const val ASYNC_COMPILE_TIMEOUT_MS = 4000L

    /** Largest side of what ArtCNN is given, halo included - keeps its feature maps small. */
    private const val MAX_INPUT = 512

    /**
     * ArtCNN's input side is rounded up to this, so bubbles of about the same size reuse its
     * working textures instead of allocating new ones - see [enlarge].
     */
    private const val INPUT_STEP = 64

    /** How long a bubble waits for its enlargement to finish on the GPU before it opens anyway. */
    private const val GPU_WAIT_TIMEOUT_MS = 1500L

    /** Largest side of the enlarged bubble when ArtCNN can't run and it is drawn directly. */
    private const val MAX_DIRECT = 2048

    private val sampler by lazy {
        WebGpuRenderer.device.createSampler(
            GPUSamplerDescriptor(magFilter = FilterMode.Linear, minFilter = FilterMode.Linear)
        )
    }

    private val byteBuffer = ByteBuffer.allocateDirect(UNIFORM_SIZE).order(ByteOrder.nativeOrder())

    /**
     * Its own instance, not the tile renderer's: that one runs on the tile worker. Kept for the
     * session, so its compiled network outlives any one bubble - see [prewarm].
     */
    private val artCnn by lazy { UpscalerArtCnn() }

    /** Whether [warmUp] has run its tiny pass of ArtCNN's whole path. */
    private var warmed = false

    /**
     * Runs [block] while handing Dawn's events their callbacks: an `...AndAwait` call resolves
     * only when something processes events, and between frames nothing else does - unpumped,
     * ArtCNN's background compile never finished and the warm-up compiled it all over again,
     * holding the render thread for a second or two.
     */
    private suspend fun <R> pumped(block: suspend () -> R): R = coroutineScope {
        val pump = launch {
            while (isActive) {
                WebGpuRenderer.instance.processEvents()
                delay(1)
            }
        }
        try {
            block()
        } finally {
            pump.cancel()
        }
    }

    /**
     * Readies everything the first bubble needs, shortly after the reader opens: ArtCNN's network
     * compiled in the background where the device allows it, then one tiny run of the whole path
     * - its textures, its resolve pipeline, the first dispatch a driver compiles lazily, and this
     * overlay's own pipeline. Whatever of that still blocks then lands while a page is being
     * read, not after a tap.
     */
    suspend fun prewarm() {
        delay(WARM_UP_DELAY_MS)
        withTimeoutOrNull(ASYNC_COMPILE_TIMEOUT_MS) { pumped { artCnn.prewarm() } }
        runCatching { WebGpuRenderer.withContext { device -> warmUp(device) } }
            .onFailure { Log.w("BubbleZoom", "Warm-up failed", it) }
    }

    private fun warmUp(device: GPUDevice) {
        val format = Hdr.frameFormat
        pipelines[format]
        val art = artCnn
        if (!art.supported || warmed) return
        val side = 64
        val input = art.input(side, format) ?: return
        val inputView = art.inputView ?: return
        val encoder = device.createCommandEncoder()
        clearedPass(encoder, inputView) {}
        art.encode(encoder, side)
        val out = texture((side - 2 * art.halo) * art.factor, format)
        val outView = out.createView()
        clearedPass(encoder, outView) { pass -> art.resolve(pass, format) }
        device.queue.submitAndRelease(encoder)
        // Freed once the GPU is done with it - only the compiling and first dispatches mattered.
        outView.close()
        out.destroyAndRelease()
        warmed = true
    }

    /**
     * Enlarges [bubble] before its first frame, on the render thread between frames, so the
     * opening animation runs smoothly from its first step instead of stalling a few frames in.
     */
    fun prepare(bubble: BubbleOverlay, screenWidth: Int, screenHeight: Int) {
        if (bubble.released || bubble.sourceView != null) return
        val device = WebGpuRenderer.device
        val format = Hdr.frameFormat
        val encoder = device.createCommandEncoder()
        enlarge(encoder, screenWidth, screenHeight, format, bubble)
        device.queue.submitAndRelease(encoder)
        bubble.maskView()
        pipelines[format]
    }

    /**
     * Waits, off the render lock, for the GPU to finish the enlargement [prepare] submitted. The
     * network takes a few hundred milliseconds on some phones: opened straight away, the
     * animation's frames queued behind it and it froze for that long just short of full size.
     */
    suspend fun awaitPrepared() {
        withTimeoutOrNull(GPU_WAIT_TIMEOUT_MS) {
            WebGpuRenderer.onDispatcher { device -> pumped { device.queue.onSubmittedWorkDone() } }
        }
    }

    private val pipelines = FormatKeyed { format ->
        val device = WebGpuRenderer.device
        val module = device.createShaderModule(
            GPUShaderModuleDescriptor(shaderSourceWGSL = GPUShaderSourceWGSL(SHADER))
        )
        // Premultiplied out, like the page it is drawn over.
        val over = GPUBlendComponent(
            srcFactor = BlendFactor.One,
            dstFactor = BlendFactor.OneMinusSrcAlpha,
            operation = BlendOperation.Add,
        )
        device.createRenderPipeline(
            GPURenderPipelineDescriptor(
                vertex = GPUVertexState(module, entryPoint = "vs_main"),
                fragment = GPUFragmentState(
                    module, entryPoint = "fs_main", targets = arrayOf(
                        GPUColorTargetState(
                            format = format, blend = GPUBlendState(color = over, alpha = over)
                        )
                    )
                ),
                primitive = GPUPrimitiveState(topology = TriangleList),
            )
        )
    }

    private fun texture(side: Int, format: Int): GPUTexture =
        WebGpuRenderer.device.createTexture(
            GPUTextureDescriptor(
                size = GPUExtent3D(side, side),
                format = format,
                usage = TextureUsage.RenderAttachment or TextureUsage.TextureBinding,
            )
        )

    /** A cleared pass over [view], for [block] to draw into. */
    private fun clearedPass(
        encoder: GPUCommandEncoder, view: GPUTextureView, block: (GPURenderPassEncoder) -> Unit
    ) {
        val pass = encoder.beginRenderPass(
            GPURenderPassDescriptor(
                colorAttachments = arrayOf(
                    GPURenderPassColorAttachment(
                        view = view,
                        loadOp = LoadOp.Clear,
                        storeOp = StoreOp.Store,
                        clearValue = GPUColor(0.0, 0.0, 0.0, 0.0),
                    )
                )
            )
        )
        try {
            block(pass)
        } finally {
            pass.endAndRelease()
        }
    }

    /**
     * Draws [page] into [dst] ([side] square) at [scale] times its size at rest, with the
     * bubble's top-left corner at pixel ([inset], [inset]). renderPage places the page at
     * `page.x + x` in units of the target's own size, so the offset is solved for that size.
     * Returns how many tiles the draw landed - zero means [dst] holds background only.
     */
    private fun drawCrop(
        pass: GPURenderPassEncoder,
        dst: GPUTexture,
        side: Int,
        page: ImagePage.ImageSingle,
        bubble: BubbleOverlay,
        screenWidth: Int,
        screenHeight: Int,
        scale: Float,
        inset: Int,
    ): Int {
        // Only the scan that supplied the mask, never the page background or other spread leaf.
        // Solve directly in source pixels, bypassing the screen/page/global offset chain.
        if (page.destroyed || side <= 0 || screenWidth <= 0 || screenHeight <= 0) return 0
        val image = bubble.sourceImage
        var stillPresent = false
        page.forEachImage { candidate, _, _ -> if (candidate === image) stillPresent = true }
        if (!stillPresent) return 0
        val mip = image.mipmaps.firstOrNull() ?: return 0
        val roi = bubble.sourceRect
        val x = BubbleZoomMath.sourceCropAxis(
            roi[0], roi[2], mip.width, (bubble.rect[2] - bubble.rect[0]) * screenWidth * scale, inset,
        ) ?: return 0
        val y = BubbleZoomMath.sourceCropAxis(
            roi[1], roi[3], mip.height, (bubble.rect[3] - bubble.rect[1]) * screenHeight * scale, inset,
        ) ?: return 0
        val tiles = mip.tilesInRect(x.source(0f), y.source(0f), x.source(side.toFloat()), y.source(side.toFloat()))
        val variant = RenderPage.variantFor(linear = true, masked = false)
        val device = WebGpuRenderer.device
        var drawn = 0
        for (tile in tiles) {
            val left = x.destination(tile.x.toFloat())
            val top = y.destination(tile.y.toFloat())
            val right = x.destination(tile.x.toFloat() + tile.texture.width)
            val bottom = y.destination(tile.y.toFloat() + tile.texture.height)
            if (right <= 0f || bottom <= 0f || left >= side || top >= side) continue
            // Existing tile shader, but a unique transform buffer per draw. A second
            // queue.writeBuffer to a reused tile buffer could alter an already encoded pass.
            val uniform = device.createBuffer(
                GPUBufferDescriptor(
                    label = "bubble-tile-uniform", size = 32L,
                    usage = BufferUsage.Uniform or BufferUsage.CopyDst
                )
            )
            try {
                RenderPage.drawTile(
                    pass, dst,
                    Image.TileForDraw(
                        tile.texture, tile.view, uniform,
                        x.tileOffset(tile.x, side), y.tileOffset(tile.y, side),
                        x.pixelsPerSourcePixel, y.pixelsPerSourcePixel,
                    ),
                    variant,
                )
                drawn++
            } finally {
                // The encoded bind group retains the buffer; close the client handle, not destroy.
                uniform.close()
            }
        }
        return drawn
    }

    /**
     * The bubble's part of the page, enlarged once for as long as it is open: drawn at the scan's
     * own resolution where the zoom asks for more than that, then doubled by ArtCNN - the network
     * the reader already uses to sharpen zoomed line art - so lettering gains real edges rather
     * than blur. Where ArtCNN can't run, the page is simply drawn at the full zoom.
     *
     * A/B diagnostic (Dec 3, 2026): ArtCNN is currently bypassed in this path - see
     * [artCnnInBubblePath] - so every bubble takes the direct draw.
     *
     * An attempt that draws zero tiles is never kept: it holds the page background only, and
     * keeping it was the blank-bubble defect - the crop drawn before its tiles arrived stayed
     * white for the bubble's whole life. Instead the attempt is dropped (and logged, see
     * [logZeroTiles]) and null returned, so [draw]'s next frame enlarges again once the crop
     * region's tiles have landed. Only a draw with real tiles in it is cached as the source.
     */
    private fun enlarge(
        encoder: GPUCommandEncoder, w: Int, h: Int, format: Int, bubble: BubbleOverlay
    ): GPUTextureView? {
        bubble.sourceView?.let { return it }
        val page = bubble.page
        val bubbleSide = max((bubble.rect[2] - bubble.rect[0]) * w, (bubble.rect[3] - bubble.rect[1]) * h)
        if (bubbleSide < 1f) return null

        // A/B diagnostic (Dec 3, 2026): ArtCNN is bypassed in the bubble path - direct draw
        // only - to test on device whether the network's resolved output is what renders
        // blank. The branch below was kept on the input draw's tile count alone; the resolved
        // output itself was never checked for content, and every other link in the chain
        // (crop geometry, input sizing, resolve halo) verified clean in the Dec 3 recon.
        // The ArtCNN code stays intact and in use elsewhere; flip this flag back on - or
        // restructure the branch into a fallback after the direct draw - once the A/B
        // verdict is in.
        val artCnnInBubblePath = false
        val art = artCnn
        if (artCnnInBubblePath && art.supported) {
            val halo = art.halo
            // Native resolution where the zoom reaches past it, and never less than half the zoom
            // - ArtCNN doubles - but small enough to keep its working textures modest.
            val native = 1f / bubble.screenPerImagePixel
            var scale = native.coerceIn(bubble.zoom / art.factor, bubble.zoom)
            scale = min(scale, (MAX_INPUT - 2 * halo) / bubbleSide)
            // Rounded up, and so its working textures - kept from one bubble to the next - are
            // reallocated only when a bubble needs a different size of them.
            val side = min(
                MAX_INPUT,
                ((bubbleSide * scale + 2 * halo).toInt() + INPUT_STEP - 1) / INPUT_STEP * INPUT_STEP,
            )
            val input = art.input(side, format)
            val inputView = art.inputView
            if (input != null && inputView != null) {
                var tiles = 0
                clearedPass(encoder, inputView) { pass ->
                    tiles = drawCrop(pass, input, side, page, bubble, w, h, scale, halo)
                }
                if (!BubbleZoomMath.keepEnlargement(tiles)) {
                    // Background only: don't feed the network a blank, and don't resolve one
                    // into the source either. Fall through to the direct draw, which asks at
                    // its own scale; if that misses too, a later frame retries.
                    logZeroTiles(bubble, artCnn = true, scale = scale)
                } else {
                    art.encode(encoder, side)
                    if (art.supported) {
                        val outSide = (side - 2 * halo) * art.factor
                        val out = texture(outSide, format)
                        val outView = out.createView()
                        clearedPass(encoder, outView) { pass -> art.resolve(pass, format) }
                        bubble.source = out
                        bubble.sourceView = outView
                        bubble.sourceScale = scale * art.factor
                        return outView
                    }
                }
            }
        }

        val scale = min(bubble.zoom, MAX_DIRECT / bubbleSide)
        val side = ceil(bubbleSide * scale).toInt().coerceIn(1, MAX_DIRECT)
        val out = texture(side, format)
        val outView = out.createView()
        var tiles = 0
        clearedPass(encoder, outView) { pass ->
            tiles = drawCrop(pass, out, side, page, bubble, w, h, scale, 0)
        }
        if (!BubbleZoomMath.keepEnlargement(tiles)) {
            logZeroTiles(bubble, artCnn = false, scale = scale)
            outView.close()
            out.destroyAndRelease()
            return null
        }
        bubble.source = out
        bubble.sourceView = outView
        bubble.sourceScale = scale
        return outView
    }

    /**
     * Records a background-only enlargement attempt with the state that explains it, so a
     * device log can tell the two ways a crop draws nothing apart: the page's mipmaps not
     * there at all yet (its tiles hadn't arrived when the bubble was enlarged) versus
     * mipmaps present but the crop's rect missing every tile (the offset solve). Either
     * way [BubbleZoomMath.keepEnlargement] has already ruled the attempt is not kept.
     */
    private fun logZeroTiles(bubble: BubbleOverlay, artCnn: Boolean, scale: Float) {
        // A spread holds no image of its own - its sides do - so walk every image the page
        // draws. Reading page.image here logged nulls for every spread, which split nothing.
        val states = mutableListOf<String>()
        bubble.page.forEachImage { image, _, _ ->
            states += "mipmapsEmpty=${image.mipmaps.isEmpty()}, mipmaps=${image.mipmaps.size}"
        }
        Log.w(
            "BubbleZoom",
            "enlarge drew 0 tiles (artCnn=$artCnn, scale=$scale, " +
                    "images=[${states.joinToString(" | ")}]); " +
                    "not caching a blank enlargement"
        )
    }

    /**
     * Draws [bubble] over [dst], which already holds its page at rest: the page dimmed, then the
     * bubble growing from where it sits to where it opens, cleaned up, with a shadow under it.
     */
    fun draw(encoder: GPUCommandEncoder, dst: GPUTexture, bubble: BubbleOverlay, progress: Float) {
        if (bubble.released || progress <= 0f) return
        val page = bubble.page
        if (page.destroyed || page.scale <= 0f) return
        val source = enlarge(encoder, dst.width, dst.height, dst.format, bubble) ?: return
        val sourceSide = bubble.source?.width ?: return

        val t = progress.coerceAtLeast(0f)
        val zoom = 1f + (bubble.zoom - 1f) * t
        val cx = bubble.centerX + (bubble.targetX - bubble.centerX) * t
        val cy = bubble.centerY + (bubble.targetY - bubble.centerY) * t

        Draw.rect(encoder, dst, 0f, 0f, 1f, 1f, ((0.45f * t.coerceAtMost(1f) * 255).toInt() shl 24))

        byteBuffer.clear()
        byteBuffer.putFloat(bubble.rect[0])
        byteBuffer.putFloat(bubble.rect[1])
        byteBuffer.putFloat(bubble.rect[2])
        byteBuffer.putFloat(bubble.rect[3])
        byteBuffer.putFloat(bubble.centerX)
        byteBuffer.putFloat(bubble.centerY)
        byteBuffer.putFloat(cx)
        byteBuffer.putFloat(cy)
        byteBuffer.putFloat(zoom)
        byteBuffer.putFloat(t.coerceAtMost(1f))
        byteBuffer.putFloat(dst.width.toFloat() / dst.height)
        byteBuffer.putFloat(bubble.sourceScale)
        byteBuffer.putFloat(dst.width.toFloat())
        byteBuffer.putFloat(dst.height.toFloat())
        byteBuffer.putFloat(sourceSide.toFloat())
        byteBuffer.putFloat(0f)
        byteBuffer.flip()
        val device = WebGpuRenderer.device
        val uniforms = device.createBuffer(
            GPUBufferDescriptor(
                size = UNIFORM_SIZE.toLong(), usage = BufferUsage.Uniform or BufferUsage.CopyDst
            )
        )
        device.queue.writeBuffer(uniforms, 0, byteBuffer)
        ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer.shared
            .recordWriteBufferLabel("bubble-tile-uniform")

        val dstView = dst.createView()
        val pass = encoder.beginRenderPass(
            GPURenderPassDescriptor(
                colorAttachments = arrayOf(
                    GPURenderPassColorAttachment(
                        view = dstView,
                        loadOp = LoadOp.Load,
                        storeOp = StoreOp.Store,
                        clearValue = GPUColor(0.0, 0.0, 0.0, 0.0),
                    )
                )
            )
        )
        try {
            val pipeline = pipelines[dst.format]
            pass.setPipeline(pipeline)
            pass.setTransientBindGroup(
                0, device.createBindGroup(
                    GPUBindGroupDescriptor(
                        layout = pipeline.groupLayout(), entries = arrayOf(
                            GPUBindGroupEntry(0, buffer = uniforms),
                            GPUBindGroupEntry(1, textureView = source),
                            GPUBindGroupEntry(2, textureView = bubble.maskView()),
                            GPUBindGroupEntry(3, sampler = sampler),
                        )
                    )
                )
            )
            pass.draw(6)
        } finally {
            pass.endAndRelease(dstView)
            uniforms.close()
        }
    }

    private const val SHADER = """
struct Uniforms {
    // The bubble's bounds on screen at rest.
    rect: vec4<f32>,
    // Its centre at rest, and where that centre is now.
    center: vec4<f32>,
    // Zoom now, how open (0-1), surface width over height, source pixels per screen pixel.
    params: vec4<f32>,
    // Surface width and height in pixels, the source's side, unused.
    size: vec4<f32>,
}

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var source: texture_2d<f32>;
@group(0) @binding(2) var shape: texture_2d<f32>;
@group(0) @binding(3) var samp: sampler;

struct VertexOutput {
    @builtin(position) position: vec4<f32>,
    @location(0) uv: vec2<f32>,
}

@vertex
fn vs_main(@builtin(vertex_index) vertex_index: u32) -> VertexOutput {
    var corners = array<vec2<f32>, 6>(
        vec2<f32>(0.0, 0.0),
        vec2<f32>(0.0, 1.0),
        vec2<f32>(1.0, 0.0),
        vec2<f32>(1.0, 0.0),
        vec2<f32>(0.0, 1.0),
        vec2<f32>(1.0, 1.0)
    );
    let pos = corners[vertex_index];
    var out: VertexOutput;
    out.position = vec4<f32>(pos.x * 2.0 - 1.0, 1.0 - pos.y * 2.0, 0.0, 1.0);
    out.uv = pos;
    return out;
}

/// Screen point [uv] traced back through the zoom to the page at rest, where the bubble was found.
fn at_rest(uv: vec2<f32>) -> vec2<f32> {
    return u.center.xy + (uv - u.center.zw) / u.params.x;
}

/// How much of the bubble covers screen point [uv]. Sharpened, since the shape is far coarser
/// than the screen.
fn coverage(uv: vec2<f32>) -> f32 {
    let m = (at_rest(uv) - u.rect.xy) / (u.rect.zw - u.rect.xy);
    if (m.x < 0.0 || m.y < 0.0 || m.x > 1.0 || m.y > 1.0) { return 0.0; }
    return smoothstep(0.4, 0.6, textureSampleLevel(shape, samp, m, 0.0).r);
}

fn luma(c: vec3<f32>) -> f32 { return dot(c, vec3<f32>(0.2126, 0.7152, 0.0722)); }

/// The enlarged page at screen point [uv], cleaned up the way lettering wants: a light unsharp
/// mask for crisp strokes, then paper nudged toward white and ink toward black - partly, so
/// lettering keeps its anti-aliasing, and only where the page is grey, so colour is left alone.
fn page_at(uv: vec2<f32>) -> vec4<f32> {
    let px = (at_rest(uv) - u.rect.xy) * u.size.xy * u.params.w;
    let st = px / u.size.z;
    let d = 1.0 / u.size.z;
    let c = textureSampleLevel(source, samp, st, 0.0);
    let around = (textureSampleLevel(source, samp, st + vec2<f32>(d, 0.0), 0.0) +
        textureSampleLevel(source, samp, st - vec2<f32>(d, 0.0), 0.0) +
        textureSampleLevel(source, samp, st + vec2<f32>(0.0, d), 0.0) +
        textureSampleLevel(source, samp, st - vec2<f32>(0.0, d), 0.0)) * 0.25;
    if (c.a <= 0.0) { return c; }
    // Premultiplied in, straight for the grading.
    var rgb = clamp((c.rgb + 0.15 * (c.rgb - around.rgb)) / c.a, vec3<f32>(0.0), vec3<f32>(1.0));
    let y = luma(rgb);
    let chroma = max(max(rgb.r, rgb.g), rgb.b) - min(min(rgb.r, rgb.g), rgb.b);
    let grey = 1.0 - smoothstep(0.06, 0.18, chroma);
    let graded = vec3<f32>(smoothstep(0.06, 0.94, y));
    rgb = mix(rgb, graded, 0.6 * grey);
    return vec4<f32>(rgb * c.a, c.a);
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    let open = u.params.y;
    let cover = coverage(in.uv);

    // A soft shadow below the bubble, lengthening as it lifts.
    let drop = vec2<f32>(0.0, 0.012 * open);
    let spread = vec2<f32>(0.01, 0.01 * u.params.z) * open;
    var shadow = 0.0;
    shadow += coverage(in.uv - drop);
    shadow += coverage(in.uv - drop + vec2<f32>(spread.x, 0.0));
    shadow += coverage(in.uv - drop - vec2<f32>(spread.x, 0.0));
    shadow += coverage(in.uv - drop + vec2<f32>(0.0, spread.y));
    shadow += coverage(in.uv - drop - vec2<f32>(0.0, spread.y));
    let shadow_alpha = 0.5 * open * shadow / 5.0;

    var front = vec4<f32>(0.0);
    if (cover > 0.0) { front = page_at(in.uv) * cover; }
    let alpha = front.a + (1.0 - front.a) * shadow_alpha;
    if (alpha <= 0.001) { discard; }
    return vec4<f32>(front.rgb, alpha);
}
"""
}
