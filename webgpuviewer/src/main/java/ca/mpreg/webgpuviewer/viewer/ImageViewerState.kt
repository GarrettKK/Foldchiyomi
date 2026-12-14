package ca.mpreg.webgpuviewer.viewer

import android.content.res.Resources
import android.util.Log
import android.view.Surface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.webgpu.GPUColor
import androidx.webgpu.GPUCommandEncoder
import androidx.webgpu.GPURenderPassColorAttachment
import androidx.webgpu.GPURenderPassDepthStencilAttachment
import androidx.webgpu.GPURenderPassDescriptor
import androidx.webgpu.GPURenderPassEncoder
import androidx.webgpu.GPUTexture
import androidx.webgpu.LoadOp
import androidx.webgpu.StoreOp
import ca.mpreg.webgpuviewer.draw.Draw
import ca.mpreg.webgpuviewer.draw.clear
import ca.mpreg.webgpuviewer.filter.FilterChain
import ca.mpreg.webgpuviewer.renderer.Downscaler
import ca.mpreg.webgpuviewer.renderer.DownscalerBox
import ca.mpreg.webgpuviewer.renderer.FrameResult
import ca.mpreg.webgpuviewer.renderer.Hdr
import ca.mpreg.webgpuviewer.renderer.Rescaler
import ca.mpreg.webgpuviewer.renderer.TileRenderer
import ca.mpreg.webgpuviewer.renderer.Upscaler
import ca.mpreg.webgpuviewer.renderer.UpscalerArtCnn
import ca.mpreg.webgpuviewer.renderer.WebGpuRenderer
import ca.mpreg.webgpuviewer.renderer.WebGpuRenderer.Companion.dispatcher
import ca.mpreg.webgpuviewer.renderer.endAndRelease
import ca.mpreg.webgpuviewer.transition.Transition
import ca.mpreg.webgpuviewer.transition.TransitionBasic
import ca.mpreg.webgpuviewer.transition.TurnGesture
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

open class ImageViewerState(var isVertical: Boolean = false, var isReversed: Boolean = false) {
    val renderer = WebGpuRenderer()

    internal val tiles = TileRenderer { invalidate() }

    /**
     * How a high-quality tile that magnifies the page is resized - see [Rescaler]. Assigning
     * drops the tiles already generated. [UpscalerArtCnn] doubles through a network first.
     */
    var upscaler: Upscaler
        get() = tiles.upscaler
        set(value) {
            tiles.upscaler = value
        }

    /** How a high-quality tile that shrinks the page is resized. [DownscalerBox] is the only one. */
    var downscaler: Downscaler
        get() = tiles.downscaler
        set(value) {
            tiles.downscaler = value
        }

    /**
     * Post-processing over the finished frame - assign [FilterChain.filters] to run some. Wired
     * to [invalidate] here, so changing a filter's settings redraws by itself.
     */
    val filters: FilterChain = renderer.filters.also { chain ->
        chain.onInvalidate = { invalidate() }
    }

    var scope: CoroutineScope? = null

    var animationJob: Job? = null

    val width get() = renderer.width
    val height get() = renderer.height

    /** Top padding clearing the display cutout, in pixels. Set by ImageViewer while [avoidCutout]. */
    var cutoutTopPx: Float = 0f

    /**
     * The reader chrome's height in surface pixels, above and below - the status bar and
     * the navigation bar as the window reports them, zero while a bar is hidden. Set by
     * ImageViewer from the real insets. A bubble opens inside what they leave - see
     * [BubbleZoomMath.clampedBubbleTransform] - so it never slides under a bar.
     */
    var bubbleChromeTopPx: Float = 0f
    var bubbleChromeBottomPx: Float = 0f

    val viewportHeight: Float
        get() = height - if (avoidCutout) cutoutTopPx else 0f

    var dpi = Resources.getSystem().displayMetrics.densityDpi / 100f
    var density: Density =
        Density(density = Resources.getSystem().displayMetrics.density, fontScale = 1f)

    /**
     * Whether a double tap zooms. Off leaves the gesture inert - the page neither zooms in nor
     * returns home - for a reader that would rather double tap did nothing at all.
     */
    var doubleTapZoomEnabled: Boolean = true

    /**
     * How long a double tap's zoom takes, in milliseconds: 500 and over springs as it always has,
     * 1 and under is instant, anything between eases over that long.
     */
    var doubleTapZoomMillis: Int = 500

    internal fun doubleTapZoomSpec(): AnimationSpec<Float> = when {
        doubleTapZoomMillis >= 500 -> spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.002f)
        doubleTapZoomMillis <= 1 -> snap()
        else -> tween(doubleTapZoomMillis, easing = FastOutSlowInEasing)
    }

    /** Whether two fingers scale the page. Off leaves the page at whatever scale it is on. */
    var pinchZoomEnabled: Boolean = true

    /** When true, images will be positioned/scaled to avoid the display cutout. */
    var avoidCutout: Boolean by mutableStateOf(false)

    /** Shift below the cutout always, rather than only when the image would overlap it. */
    var alwaysAvoidCutout: Boolean by mutableStateOf(false)

    private var suppressPageChange = false

    var pageOffset = 0f
        set(value) {
            if (value.isNaN() || value.isInfinite()) return
            var v = value
            var pageDelta = 0

            if (!suppressPageChange) {
                // Guards a haveNext/havePrev stuck true against a pathological page provider.
                var guard = 0
                while (v >= 1f && haveNext && guard++ < 1000) {
                    pageDelta += 1
                    v -= 1f
                }
                guard = 0
                while (v <= -1f && havePrev && guard++ < 1000) {
                    pageDelta -= 1
                    v += 1f
                }
            }

            // Numeric test first: haveNext/havePrev reach fetchPage, which resolves a page and
            // may trim a cache to do it, and every animation frame sets this with |v| under 1.
            if (v > 1f && !haveNext) v = 1f
            if (v < -1f && !havePrev) v = -1f

            val settling = field != 0f && v == 0f

            field = v

            if (pageDelta != 0) {
                dropBubble()
                dropGuided()
                // Dragged all the way over: the turn that a release or a tap reports happened
                // under the finger instead.
                if (turnHeld) onPageTurn?.runCatching { invoke() }
                onPageChange?.runCatching { invoke(if (isReversed) -pageDelta else pageDelta) }
            }

            // Rotate rather than invalidate: onPageChange already moved what backs getPage, so a
            // slot often holds a valid render of the new current page.
            if (settling) {
                val current = getPage(0)
                if (current != null) Transition.rotateCacheOnPageChange(current) else Transition.invalidateCache()
            }
        }

    private fun setPageOffsetDirect(value: Float) {
        suppressPageChange = true
        pageOffset = value
        suppressPageChange = false
    }

    private var turn = 0

    fun animatePageTurn(direction: Int) {
        animationJob?.cancel()
        // cancel() doesn't wait: a turn started while the last one unwinds would otherwise have
        // its own transitionFromPage - set just before this call - cleared by that finally.
        val id = ++turn
        dropBubble()
        dropGuided()
        turnHeld = false
        turnAuto = true
        onPageTurn?.runCatching { invoke() }
        animationJob = scope?.launch {
            setPageOffsetDirect(direction.toFloat())
            invalidate()
            try {
                Animatable(direction.toFloat()).animateTo(
                    0f, animationSpec = spring(
                        stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.002f
                    )
                ) {
                    setPageOffsetDirect(value)
                    invalidate()
                }
            } finally {
                // Cancelled or not: getPage provides the right page from here.
                if (turn == id) transitionFromPage = null
            }
            // Outside the try - a cancelled turn leaves the offset to its successor.
            setPageOffsetDirect(0f)
            invalidate()
        }
    }

    val havePrev get() = getPage(if (isReversed) 1 else -1) != null
    val haveNext get() = getPage(if (isReversed) -1 else 1) != null

    var fetchPage: ((Int) -> ImagePage?)? = null

    /** Once per outage, on the render dispatcher - see [FrameResult.Unavailable]. */
    var onRenderUnavailable: ((String?) -> Unit)? = null

    var onPageChange: ((Int) -> Unit)? = null

    /**
     * A page is turning over: let go past the middle, sent by a tap or key, or dragged all the
     * way. Once per turn, as it starts - for a sound to go with the motion. A drag let go short
     * of the middle settles back and isn't one.
     */
    var onPageTurn: (() -> Unit)? = null

    /**
     * The surface's size actually changed - sent from [resize] once [width]/[height] already
     * read the new size, and invoked outside this state's monitor so the listener may take
     * its own locks. Anything size-specific that must be rebuilt against the new size belongs
     * here, not in a configuration callback: that fires while the old size is still current.
     */
    var onResized: (() -> Unit)? = null
    var onTap: ((Offset) -> Unit)? = null
    var onLongTap: ((Offset) -> Unit)? = null

    /** Override for the "from" page during far navigation animation */
    var transitionFromPage: ImagePage? = null

    /** Whether a double tap on a speech bubble opens it enlarged - see [showBubble]. */
    var bubbleZoomEnabled: Boolean = true

    /**
     * Whether the double tap itself looks for a bubble before zooming. Off, the reader opens
     * bubbles some other way - by calling [showBubble] from its own gesture.
     */
    var bubbleZoomOnDoubleTap: Boolean = true

    /**
     * Whether a double tap on artwork zooms to the panel under it - see [zoomToPanel] - rather
     * than zooming in by a fixed step.
     */
    var panelZoomEnabled: Boolean = false

    /** The speech bubble open over the page, if any - see [BubbleZoom]. */
    @Volatile
    internal var bubble: BubbleOverlay? = null
        private set

    private var bubbleJob: Job? = null

    /** True while a bubble is open, or closing: the next touch only closes it. */
    val bubbleShown: Boolean get() = bubble != null

    /**
     * Opens the speech bubble under [tap] (normalised screen coordinates) enlarged over the page,
     * as Google Play Books does. False where there is none - the page isn't at rest, or nothing
     * there looks like a bubble - so the caller can zoom as usual instead.
     */
    suspend fun showBubble(tap: Offset): Boolean {
        if (!bubbleZoomEnabled || pageOffset != 0f || bubble != null) return false
        val page = getPage(0) as? ImagePage.ImageSingle ?: return false
        // Smart-fit-stretched pages included: detection and the crop solve against the
        // placement the draw uses, vertical stretch and all - see BubbleZoom.imageAt.
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return false
        val found = withContext(Dispatchers.Default) {
            runCatching { BubbleZoom.detect(page, w, h, tap.x, tap.y, bubbleChromeTopPx, bubbleChromeBottomPx) }
                .onFailure { Log.w("ImageViewerState", "Bubble detection failed", it) }
                .getOrNull()
        } ?: return false
        // The page may have turned while it looked.
        if (getPage(0) !== page || pageOffset != 0f || bubble != null) return false
        // Shown at progress 0 - nothing drawn - while it is enlarged, then animated: enlarging
        // inside the animation would stall its first frames and make it jump.
        bubble = found
        runCatching {
            WebGpuRenderer.withContext { BubbleZoom.prepare(found, w, h) }
            BubbleZoom.awaitPrepared()
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w("ImageViewerState", "Bubble preparation failed", it)
        }
        if (bubble === found) animateBubble(found, 1f)
        return true
    }

    /**
     * A tap while a bubble is open. On the bubble itself, or where no other bubble lies, it
     * closes; on another bubble, that one opens in its place, so reading on needs one tap per
     * bubble rather than a close and a double tap.
     */
    suspend fun tapOnBubble(tap: Offset) {
        val current = bubble ?: return
        val halfWidth = (current.rect[2] - current.rect[0]) * current.zoom * 0.5f
        val halfHeight = (current.rect[3] - current.rect[1]) * current.zoom * 0.5f
        val onBubble = abs(tap.x - current.targetX) <= halfWidth && abs(tap.y - current.targetY) <= halfHeight
        if (onBubble || current.progress < 1f) {
            dismissBubble()
            return
        }
        val page = current.page
        val w = width
        val h = height
        val found = if (w > 0 && h > 0) {
            withContext(Dispatchers.Default) {
                runCatching { BubbleZoom.detect(page, w, h, tap.x, tap.y, bubbleChromeTopPx, bubbleChromeBottomPx) }
                    .onFailure { Log.w("ImageViewerState", "Bubble detection failed", it) }
                    .getOrNull()
            }
        } else {
            null
        }
        if (bubble !== current) return
        if (found == null || found.rect.contentEquals(current.rect) || getPage(0) !== page || pageOffset != 0f) {
            dismissBubble()
            return
        }
        switchBubble(current, found)
    }

    /** The page's bubbles in reading order, found once per page - see [stepBubble]. */
    private var sequence: List<BubbleOverlay>? = null
    private var sequencePage: ImagePage? = null
    private var bubblePrefetchJob: Job? = null
    private var bubblePrefetchPage: ImagePage? = null

    private fun scheduleBubblePrefetch(page: ImagePage.ImageSingle) {
        if (!bubbleZoomEnabled || this is ImageViewerContinuousState || bubblePrefetchPage === page) return
        val activeScope = scope ?: return
        bubblePrefetchPage = page
        bubblePrefetchJob?.cancel()
        bubblePrefetchJob = activeScope.launch(Dispatchers.Default) {
            delay(150L)
            if (getPage(0) !== page || pageOffset != 0f) return@launch
            try {
                BubbleZoom.prewarmPageCache(page, isReversed)
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun sequenceFor(page: ImagePage.ImageSingle, current: BubbleOverlay): List<BubbleOverlay> {
        // Cached, unless the open bubble isn't in it: then it is placed in the order as well.
        sequence?.takeIf { sequencePage === page && it.any { b -> b === current || b.rect.contentEquals(current.rect) } }
            ?.let { return it }
        val w = width
        val h = height
        val found = if (w > 0 && h > 0) {
            withContext(Dispatchers.Default) {
                runCatching {
                    BubbleZoom.detectAll(
                        page, w, h, isReversed, include = current,
                        chromeTopPx = bubbleChromeTopPx, chromeBottomPx = bubbleChromeBottomPx,
                    )
                }
                    .onFailure { Log.w("ImageViewerState", "Bubble sequence failed", it) }
                    .getOrDefault(emptyList())
            }
        } else {
            emptyList()
        }
        sequence = found
        sequencePage = page
        return found
    }

    /**
     * Opens the bubble [delta] places on from the open one in reading order - the next for 1,
     * the previous for -1 - and closes it past either end. The order comes from the page's
     * panels, so it can be wrong on an unusual layout; a tap on any bubble puts it right.
     */
    suspend fun stepBubble(delta: Int) {
        val current = bubble ?: return
        if (current.progress < 1f) return
        val page = current.page
        val all = sequenceFor(page, current)
        if (bubble !== current) return
        if (all.isEmpty() || getPage(0) !== page || pageOffset != 0f) {
            dismissBubble()
            return
        }
        // The open bubble is in the order, itself or as the sequence's own find of it.
        val at = all.indexOfFirst { it === current || it.rect.contentEquals(current.rect) }
            .takeIf { it >= 0 } ?: all.indices.minByOrNull {
            abs(all[it].centerX - current.centerX) + abs(all[it].centerY - current.centerY)
        } ?: 0
        val target = at + delta
        if (target !in all.indices) {
            dismissBubble()
            return
        }
        switchBubble(current, all[target].fresh())
    }

    /**
     * Opens the bubble a directional [swipe] picks from the open one - see
     * [BubbleNavigation]: horizontal swipes step along the reading direction (reversed in a
     * right-to-left book, as [sequenceFor]'s order already is), vertical swipes drop a line.
     * Edges clamp: a swipe past either end, or past the first or last line, leaves the open
     * bubble where it is rather than closing it, as the linear [stepBubble] does.
     */
    suspend fun swipeBubble(swipe: BubbleNavigation.Swipe) {
        val current = bubble ?: return
        if (current.progress < 1f) return
        val page = current.page
        val all = sequenceFor(page, current)
        if (bubble !== current) return
        if (all.isEmpty() || getPage(0) !== page || pageOffset != 0f) {
            dismissBubble()
            return
        }
        // The open bubble is in the order, itself or as the sequence's own find of it.
        val at = all.indexOfFirst { it === current || it.rect.contentEquals(current.rect) }
            .takeIf { it >= 0 } ?: all.indices.minByOrNull {
            abs(all[it].centerX - current.centerX) + abs(all[it].centerY - current.centerY)
        } ?: 0
        val target = BubbleNavigation.navigate(
            all.map { BubbleNavigation.BubbleBounds(it.rect[0], it.rect[1], it.rect[2], it.rect[3]) },
            at,
            isReversed,
            swipe,
        )
        if (target !in all.indices || target == at) return
        switchBubble(current, all[target].fresh())
    }

    /** Closes [current] quickly and opens [next] in its place - the next in reading order, or a tapped one. */
    private suspend fun switchBubble(current: BubbleOverlay, next: BubbleOverlay) {
        val w = width
        val h = height
        // The open one drops back quickly, then the next rises as a fresh one would.
        bubbleJob?.cancel()
        Animatable(current.progress).animateTo(0f, animationSpec = tween(120, easing = FastOutSlowInEasing)) {
            current.progress = value
            invalidate()
        }
        if (bubble !== current) return
        bubble = next
        releaseBubble(current)
        runCatching {
            WebGpuRenderer.withContext { BubbleZoom.prepare(next, w, h) }
            BubbleZoom.awaitPrepared()
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w("ImageViewerState", "Bubble preparation failed", it)
        }
        if (bubble === next) animateBubble(next, 1f)
    }

    /**
     * Zooms the page to frame the panel under [tap] (normalised screen coordinates), where
     * [panelZoomEnabled] and the page is at rest with a panel there - see [PanelZoom]. False
     * otherwise, so the caller can zoom as usual instead.
     */
    suspend fun zoomToPanel(tap: Offset): Boolean {
        if (!panelZoomEnabled || pageOffset != 0f || bubble != null) return false
        val page = getPage(0) as? ImagePage.ImageSingle ?: return false
        if (!page.atHomeScale) return false
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return false
        val rect = withContext(Dispatchers.Default) {
            runCatching { PanelZoom.detect(page, w, h, tap.x, tap.y) }
                .onFailure { Log.w("ImageViewerState", "Panel detection failed", it) }
                .getOrNull()
        } ?: return false
        if (getPage(0) !== page || pageOffset != 0f || !page.atHomeScale) return false

        // Scaled to fit with a little room, about the screen's centre, then moved so the panel's
        // centre lands there: on screen a page point sits at 0.5 + scale * (page.x + k) for a k
        // of its own, so a point now at c moves to the centre when page.x drops by (c - 0.5) / scale.
        val panelWidth = (rect[2] - rect[0]) * w
        val panelHeight = (rect[3] - rect[1]) * h
        if (panelWidth <= 0f || panelHeight <= 0f) return false
        val fit = min(w / panelWidth, viewportHeight / panelHeight) * PANEL_FRAME
        val targetScale = (page.scale * fit).coerceIn(page.minScale, page.maxScale)
        val centerX = (rect[0] + rect[2]) * 0.5f
        val centerY = (rect[1] + rect[3]) * 0.5f
        val targetX = (page.x - (centerX - 0.5f) / page.scale).coerceIn(page.minX(targetScale), page.maxX(targetScale))
        val targetY = (page.y - (centerY - 0.5f) / page.scale).coerceIn(page.minY(targetScale), page.maxY(targetScale))
        // Paced like the double tap zoom it stands in for, so zooming in and back out match.
        page.animateTo(
            targetX = targetX, targetY = targetY, targetScale = targetScale,
            animationSpec = doubleTapZoomSpec(),
        )
        return true
    }

    /** Closes the open bubble back into the page. */
    fun dismissBubble() {
        val current = bubble ?: return
        animateBubble(current, 0f) {
            if (bubble === current) {
                bubble = null
                releaseBubble(current)
            }
        }
    }

    /** Drops the open bubble at once, for a page that is going away. */
    private fun dropBubble() {
        bubblePrefetchJob?.cancel()
        bubblePrefetchJob = null
        bubblePrefetchPage = null
        sequence = null
        sequencePage = null
        val current = bubble ?: return
        bubbleJob?.cancel()
        bubble = null
        releaseBubble(current)
        invalidate()
    }

    /** The guided reading session walking the current page's panels, if one is running. */
    @Volatile
    private var guidedSession: GuidedReadingSession? = null

    /** True while a guided reading session is running on the current page. */
    val guidedActive: Boolean get() = guidedSession != null

    /**
     * Begins guided reading on the current page: a session is built from the page's
     * InkMap and its first stop framed. False, quietly and leaving no session, where the
     * page cannot be walked - no InkMap yet, a spread side still undecoded, or the
     * continuous viewer: see [GuidedReadingSession.begin].
     */
    suspend fun beginGuidedReading(): Boolean {
        if (guidedSession != null) return false
        val session = GuidedReadingSession.begin(this) ?: return false
        guidedSession = session
        if (!session.showCurrent()) {
            guidedSession = null
            return false
        }
        return true
    }

    /**
     * Steps the running session one stop [forward] (in reading order) or back; true when
     * it moved. A step that cannot move - the end of the stops, or the session's page
     * gone from under it - ends the session instead; at an end the page goes home, so
     * stepping past the last panel hands the reader the page back whole.
     */
    fun stepGuidedReading(forward: Boolean): Boolean {
        val session = guidedSession ?: return false
        if (if (forward) session.next() else session.previous()) return true
        val atEnd = if (forward) session.index >= session.size - 1 else session.index <= 0
        endGuidedReading(restore = atEnd)
        return false
    }

    /** Ends the running session, if any; [restore] sends the page home to its full view. */
    fun endGuidedReading(restore: Boolean = false) {
        guidedSession = null
        if (restore) getPage(0)?.home()
    }

    /** Drops the session at once, for a page that is going away - see [dropBubble]. */
    private fun dropGuided() {
        guidedSession = null
    }

    private fun animateBubble(target: BubbleOverlay, to: Float, then: () -> Unit = {}) {
        bubbleJob?.cancel()
        bubbleJob = scope?.launch {
            // Paced like the double tap zoom; at its normal setting a quick spring with a
            // little overshoot on the way out.
            val spec: AnimationSpec<Float> = when {
                doubleTapZoomMillis <= 1 -> snap()
                doubleTapZoomMillis < 500 -> tween(doubleTapZoomMillis, easing = FastOutSlowInEasing)
                else -> spring(
                    dampingRatio = if (to > 0f) 0.8f else 1f,
                    stiffness = 900f,
                    visibilityThreshold = 0.002f,
                )
            }
            Animatable(target.progress).animateTo(to, animationSpec = spec) {
                target.progress = value
                invalidate()
            }
            then()
            invalidate()
        }
    }

    /**
     * Its GPU resources go on the render thread, after any frame already drawing with them.
     * ArtCNN's working textures stay, for the next bubble.
     */
    private fun releaseBubble(overlay: BubbleOverlay) {
        post { overlay.release() }
    }

    // One instance for this state's lifetime, so [cleanup] can tell its own from a successor's.
    private val invalidateCallback: () -> Unit = { invalidate() }

    /**
     * The page [index] steps from current. [isReversed] plays no part here - [fetchPage] and
     * [onPageChange] are what decide what a step actually means.
     */
    fun getPage(index: Int): ImagePage? {
        return fetchPage?.invoke(index)?.also { it.attach(this, scope, invalidateCallback) }
    }

    /**
     * What the last [captureRenderState] drew with, and so what [ImagePage.isOnScreen] answers
     * from. Off the last frame, not re-fetched: changing which pages show draws its own frame.
     */
    @Volatile
    protected var onScreenPages: List<ImagePage> = emptyList()

    internal fun isOnScreen(page: ImagePage): Boolean = onScreenPages.any { it.covers(page) }

    @Synchronized
    fun init(scope: CoroutineScope, surface: Surface, width: Int, height: Int) {
        this.renderer.init(scope, surface, width, height)
        this.scope = scope
        // The paged viewer only - the continuous one has no bubble zoom.
        if (bubbleZoomEnabled && this !is ImageViewerContinuousState) post { BubbleZoom.prewarm() }
        Hdr.requestFrame = invalidateCallback

        // On [dispatcher] and drained under the lock, as [post] itself would have run them.
        scope.launch(dispatcher) {
            val pending = synchronized(this@ImageViewerState) {
                _postInit.toList().also { _postInit.clear() }
            }
            pending.forEach { it() }
        }
    }

    fun resize(width: Int, height: Int) {
        val changed = synchronized(this) {
            val oldWidth = this.width
            val oldHeight = this.height
            renderer.resize(width, height)
            invalidate()
            this.width != oldWidth || this.height != oldHeight
        }
        if (changed) onResized?.invoke()
    }

    var firstPos = Offset.Zero
    var currentPos = Offset.Zero

    /** A finger is on the page turn right now - [currentPos] is where it is. */
    @Volatile
    var turnHeld = false

    /** [pageOffset] when the finger last let go of a turn - where its settle started from. */
    @Volatile
    var turnReleaseOffset = 0f

    /** The turn in flight came from [animatePageTurn] (a tap or key), not a drag. */
    @Volatile
    var turnAuto = false

    var transition: Transition = if (isVertical) TransitionBasic.Vertical else TransitionBasic

    // Anything changed since the last frame, however many invalidates said so.
    private val dirty = AtomicBoolean(true)

    @Volatile
    private var reportedUnavailable = false

    @Volatile
    private var retries = 0

    // Wakes [collect] when there is nothing to draw. Buffered, so no send races [dirty]'s check.
    private val renderWake = Channel<Unit>(Channel.CONFLATED)

    fun invalidate() {
        dirty.set(true)
        renderWake.trySend(Unit)
    }

    /**
     * Draw at most one frame per display frame, for as long as anything is [dirty].
     *
     * A frame loop, not a pass per invalidate: a fling step, a fade step, a decode and the tile
     * worker all land in one frame. [renderWake] carries no count, so a draw clearing [dirty]
     * doesn't leave that frame's remaining invalidates to wait out a frame each.
     *
     * Nothing may be awaited between the frame wait and the capture, the draw included: this
     * registers as an awaiter mid-draw to land in the next frame's batch, behind the animation,
     * and registering after that batch has gone out costs a frame every frame.
     */
    suspend fun collect() = coroutineScope {
        val frameClock = currentCoroutineContext()[MonotonicFrameClock]
        var drawing: Job? = null
        while (true) {
            // Paced either way: called without a clock, the loop would spin on whatever is dirty.
            if (frameClock != null) frameClock.withFrameNanos { } else delay(8)
            // Still drawing: leave [dirty] set for the next frame.
            if (drawing?.isActive == true) continue
            // Anything invalidating from here belongs to the next frame.
            if (!dirty.getAndSet(false)) {
                renderWake.receive()
                continue
            }
            // Drop the wake this frame's invalidate left, or going idle costs a spurious one.
            renderWake.tryReceive()
            // Captured here, drawn on the GPU thread below - see this function's doc.
            val snapshot = captureRenderState() ?: continue
            drawing = launch(dispatcher) {
                when (renderer.render { encoder, texture ->
                    renderSnapshot(encoder, texture, snapshot)
                }) {
                    FrameResult.Drawn -> {
                        reportedUnavailable = false
                        retries = 0
                    }

                    // Past the cap, park until something else invalidates.
                    FrameResult.Retry -> if (++retries <= MAX_RETRIES) invalidate()

                    // No invalidate: leaving [dirty] clear parks the loop on [renderWake] rather
                    // than spinning the frame clock, and a later resize still wakes it.
                    FrameResult.Unavailable -> if (!reportedUnavailable) {
                        reportedUnavailable = true
                        val reason = WebGpuRenderer.unavailableReason ?: "no render surface"
                        Log.e("ImageViewerState", "Nothing can be drawn: $reason")
                        onRenderUnavailable?.runCatching { invoke(reason) }
                    }
                }
            }
        }
    }

    protected open fun captureRenderState(): Any? {
        val currentPage = getPage(0) ?: run {
            onScreenPages = emptyList()
            return EmptySnapshot
        }
        val offset = pageOffset
        val adjacentPage = when {
            offset == 0f -> null
            // Use override if set (for far navigation)
            transitionFromPage != null -> transitionFromPage
            offset > 0f -> getPage(if (isReversed) -1 else 1)
            else -> getPage(if (isReversed) 1 else -1)
        }
        // Only prewarms while at rest - see renderSnapshot - so a turn in flight needs no lookup.
        val nextPage = if (offset == 0f) getPage(1) else null
        onScreenPages = listOfNotNull(currentPage, adjacentPage)
        return RenderSnapshot(
            currentPage, adjacentPage, nextPage, offset, transition, firstPos, currentPos,
            TurnGesture(turnHeld, turnAuto, turnReleaseOffset),
            bubble?.takeIf { offset == 0f && it.page === currentPage },
            bubble?.progress ?: 0f,
        )
    }

    private object EmptySnapshot

    private companion object {
        const val MAX_RETRIES = 10

        /** How much of the screen a framed panel takes across or down. */
        const val PANEL_FRAME = 0.94f
    }

    private class RenderSnapshot(
        val currentPage: ImagePage,
        val adjacentPage: ImagePage?,
        val nextPage: ImagePage?,
        val offset: Float,
        val transition: Transition,
        val firstPos: Offset,
        val currentPos: Offset,
        val gesture: TurnGesture,
        val bubble: BubbleOverlay?,
        val bubbleProgress: Float,
    )

    /**
     * Run [block] against a render pass over [texture], ending it afterwards either way - a draw
     * that throws still closes the pass, and [WebGpuRenderer.render] makes it a dropped frame.
     * Owned here because only the whole frame's contents decide where a pass starts and ends.
     *
     * Always clears: `getCurrentTexture` rotates buffers, so loading would show stale content.
     */
    protected fun renderPass(
        encoder: GPUCommandEncoder,
        texture: GPUTexture,
        clearColor: Int = 0,
        block: (GPURenderPassEncoder) -> Unit
    ) {
        val targetView = texture.createView()
        val pass = encoder.beginRenderPass(
            GPURenderPassDescriptor(
                colorAttachments = arrayOf(
                    GPURenderPassColorAttachment(
                        view = targetView,
                        loadOp = LoadOp.Clear,
                        storeOp = StoreOp.Store,
                        clearValue = GPUColor(
                            ((clearColor shr 16) and 0xFF) / 255.0,
                            ((clearColor shr 8) and 0xFF) / 255.0,
                            (clearColor and 0xFF) / 255.0,
                            ((clearColor ushr 24) and 0xFF) / 255.0,
                        )
                    )
                ),
                // Fresh each frame: the tile blit marks what it covered so masked draws skip
                // re-shading it. Discarded afterward - nothing reads it across frames.
                depthStencilAttachment = GPURenderPassDepthStencilAttachment(
                    view = tiles.stencilViewFor(texture),
                    stencilLoadOp = LoadOp.Clear,
                    stencilStoreOp = StoreOp.Discard,
                    stencilClearValue = 0,
                )
            )
        )
        try {
            block(pass)
        } finally {
            pass.endAndRelease(targetView)
        }
    }

    protected open suspend fun renderSnapshot(
        encoder: GPUCommandEncoder, texture: GPUTexture, snapshot: Any
    ) {
        if (snapshot === EmptySnapshot) {
            Draw.clear(encoder, texture, 0)
            return
        }
        val s = snapshot as RenderSnapshot
        tiles.newFrame()
        val page = s.currentPage

        if (s.adjacentPage != null && s.offset != 0f) {
            s.transition.render(
                page, s.adjacentPage, encoder, texture, s.offset, s.firstPos, s.currentPos, tiles,
                s.gesture,
            )
            return
        }

        val covered = page.drawLive(encoder, texture, tiles)
        s.bubble?.let { BubbleZoom.draw(encoder, texture, it, s.bubbleProgress) }

        // Once the current page's tiles settle, prewarm the next page's, so a transition into it
        // starts mostly sharp. Gated on atHome: the tile cache is keyed by (x, y, scale).
        if (covered && page is ImagePage.ImageSingle && page.atHome) {
            scheduleBubblePrefetch(page)
            val next = s.nextPage as? ImagePage.ImageSingle
            if (next != null && next.highQuality && !next.isAnimated && next.atHome) {
                tiles.prewarm(next, texture)
            }
        }
    }

    private val _postInit = mutableListOf<(suspend () -> Unit)>()

    @Synchronized
    fun post(fn: suspend () -> Unit) {
        val activeScope = scope
        if (activeScope?.isActive == true) {
            activeScope.launch(dispatcher) {
                fn()
            }
        } else {
            _postInit.add(fn)
        }
    }

    fun cleanup() {
        animationJob?.cancel()
        bubblePrefetchJob?.cancel()
        bubblePrefetchJob = null
        bubblePrefetchPage = null
        bubbleJob?.cancel()
        bubble?.let { overlay ->
            bubble = null
            overlay.release()
        }
        onScreenPages = emptyList()
        // Held by an object that outlives this state, so it has to be dropped by hand - but only
        // if it is still ours: a replacement viewer inits before the one it replaces cleans up.
        if (Hdr.requestFrame === invalidateCallback) Hdr.requestFrame = null
        Transition.releasePagesOf(this)
        tiles.cleanup()
        renderer.cleanup()
    }
}