package ca.mpreg.webgpuviewer.viewer

import ca.mpreg.webgpuviewer.renderer.Image
import ca.mpreg.webgpuviewer.renderer.InkMap
import ca.mpreg.webgpuviewer.renderer.WebGpuRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * Guided reading over the original page texture, in dialogue mode: balloon stops
 * where the detector finds dialogue, panel stops for wordless panels, and the full
 * page - never a silent skip - where detection is ambiguous (see [GuidedReadingPlan]).
 * Caller owns this short-lived session on the viewer thread; no UI or preference changes.
 * A replaced page, changed reading direction, or missing image declines rather than jumping.
 */
class GuidedReadingSession private constructor(
    private val state: ImageViewerState,
    private val page: ImagePage.ImageSingle,
    private val reversed: Boolean,
    private val targets: List<Target>,
) {
    private data class Source(val image: Image, val slot: Int, val map: InkMap, val openEdge: Int)
    private data class Target(val image: Image, val slot: Int, val stop: GuidedReadingPlan.Stop)

    var index: Int = 0
        private set
    val size: Int get() = targets.size
    val currentId: String get() = targets[index].stop.id

    /** IDs are source-local; the slot distinguishes two identical regions in a spread. */
    val currentSourceSlot: Int get() = targets[index].slot

    fun showCurrent(): Boolean = frame(index)
    fun next(): Boolean = step(true)
    fun previous(): Boolean = step(false)

    private fun step(forward: Boolean): Boolean {
        val at = GuidedReadingSource.step(index, targets.size, forward) ?: return false
        if (at == index) return false
        if (!frame(at)) return false
        index = at
        return true
    }

    private fun frame(at: Int): Boolean {
        if (state.getPage(0) !== page || state.pageOffset != 0f ||
            state.bubbleShown || state.isReversed != reversed) return false
        val w = state.width
        val h = state.height
        val stretch = page.homeStretchY
        if (w <= 0 || h <= 0 || state.viewportHeight <= 0f ||
            !page.scale.isFinite() || page.scale <= 0f || !stretch.isFinite() || stretch <= 0f) return false

        val target = targets[at]
        var rect: FloatArray? = null
        page.forEachImage { image, offsetX, imageScale ->
            val slot = if (page is ImagePage.ImageSpread) {
                if (offsetX < 0f) -1 else 1
            } else 0
            if (image === target.image && slot == target.slot) {
                // Same constituent placement as BubbleZoom.imageAt, including Smart Fit stretch.
                val placeX = (page.x + offsetX / w + WebGpuRenderer.offsetX) / imageScale -
                    WebGpuRenderer.offsetX
                val placeY = (page.y + WebGpuRenderer.offsetY) / imageScale - WebGpuRenderer.offsetY
                val placement = image.placement(w, h, placeX, placeY,
                    page.scale * imageScale, page.scale * imageScale * stretch)
                rect = GuidedReadingSource.project(target.stop.bounds, placement)
            }
        }
        val box = rect ?: return false
        val bw = (box[2] - box[0]) * w
        val bh = (box[3] - box[1]) * h
        if (bw <= 0f || bh <= 0f || !bw.isFinite() || !bh.isFinite()) return false
        val fit = min(w / bw, state.viewportHeight / bh) * 0.94f
        val scale = (page.scale * fit).coerceIn(page.minScale, page.maxScale)
        val cx = (box[0] + box[2]) * 0.5f
        val cy = (box[1] + box[3]) * 0.5f
        val x = (page.x - (cx - 0.5f) / page.scale).coerceIn(page.minX(scale), page.maxX(scale))
        val y = (page.y - (cy - 0.5f) / (page.scale * stretch)).coerceIn(page.minY(scale), page.maxY(scale))
        page.animateTo(targetX = x, targetY = y, targetScale = scale)
        return true
    }

    companion object {
        /** Run on the viewer thread. Detector work is offloaded; no GPU resources are allocated. */
        suspend fun begin(state: ImageViewerState): GuidedReadingSession? {
            if (state is ImageViewerContinuousState || state.pageOffset != 0f || state.bubbleShown) return null
            val page = state.getPage(0) as? ImagePage.ImageSingle ?: return null
            val reversed = state.isReversed
            val sources = mutableListOf<Source>()
            var missing = false
            page.forEachImage { image, offsetX, _ ->
                val map = image.inkMap
                if (map == null) missing = true
                else {
                    val slot = if (page is ImagePage.ImageSpread) {
                        if (offsetX < 0f) -1 else 1
                    } else 0
                    // Same seam rule as BubbleZoom: a spread side's inner edge is open,
                    // so a balloon cut by the seam still counts on that side.
                    val openEdge = when {
                        page !is ImagePage.ImageSpread -> BubbleDetector.NO_EDGE
                        offsetX < 0f -> BubbleDetector.RIGHT_EDGE
                        else -> BubbleDetector.LEFT_EDGE
                    }
                    sources += Source(image, slot, map, openEdge)
                }
            }
            // Do not silently skip an undecoded spread side.
            if (missing || sources.isEmpty() ||
                (page is ImagePage.ImageSpread && sources.size != 2)) return null
            val ordered = if (reversed) sources.asReversed() else sources
            val direction = if (reversed) GuidedReadingPlan.Direction.RTL else GuidedReadingPlan.Direction.LTR
            val targets = withContext(Dispatchers.Default) {
                ordered.flatMap { source ->
                    val map = source.map
                    if (map.width <= 0 || map.height <= 0 ||
                        map.width.toLong() * map.height != map.luma.size.toLong()) return@withContext emptyList()
                    val regions = PanelZoom.panelOrder(map, reversed)
                        .mapNotNull { GuidedReadingSource.region(it, map.width, map.height) }
                    // The detector's real balloons, in the same source-normalized
                    // form as the panels. A valid empty list (detector ran, found
                    // none) stays distinct from invalid or ambiguous detections:
                    // GuidedReadingPlan.build turns the former into panel stops and
                    // the latter into the full-page stop, never a silent omission.
                    // Detector bounds are padded past the image edge, so balloons
                    // convert through clippedRegion - padding alone must never
                    // drop a successful detection (e.g. one touching the seam).
                    val balloons = BubbleZoom.findAll(map, source.openEdge)
                        .mapNotNull {
                            GuidedReadingSource.clippedRegion(
                                intArrayOf(it.x0, it.y0, it.x0 + it.width, it.y0 + it.height),
                                map.width, map.height,
                            )
                        }
                    val plan = GuidedReadingPlan.build(
                        regions, balloons, GuidedReadingPlan.Mode.DIALOGUE, direction,
                    )
                    plan.stops.map { Target(source.image, source.slot, it) }
                }
            }
            if (targets.isEmpty() || state.getPage(0) !== page || state.pageOffset != 0f ||
                state.bubbleShown || state.isReversed != reversed) return null
            return GuidedReadingSession(state, page, reversed, targets)
        }
    }
}
