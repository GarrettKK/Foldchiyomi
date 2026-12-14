package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.webgpu.GPUTexture
import ca.mpreg.imagedecoder.ImageDecoder
import ca.mpreg.webgpuviewer.ImageView
import ca.mpreg.webgpuviewer.closeTo
import ca.mpreg.webgpuviewer.draw.Font
import ca.mpreg.webgpuviewer.draw.TextAlign
import ca.mpreg.webgpuviewer.renderer.GainmapInput
import ca.mpreg.webgpuviewer.renderer.Image
import ca.mpreg.webgpuviewer.transition.Transition
import ca.mpreg.webgpuviewer.transition.TransitionBasic
import ca.mpreg.webgpuviewer.transition.TransitionCube
import ca.mpreg.webgpuviewer.transition.TransitionCubeOuter
import ca.mpreg.webgpuviewer.transition.TransitionCurl
import ca.mpreg.webgpuviewer.transition.TransitionFade
import ca.mpreg.webgpuviewer.transition.TransitionFadeWhite
import ca.mpreg.webgpuviewer.transition.TransitionFlipLeft
import ca.mpreg.webgpuviewer.transition.TransitionFlipRight
import ca.mpreg.webgpuviewer.transition.TransitionNone
import ca.mpreg.webgpuviewer.transition.TransitionSphere
import ca.mpreg.webgpuviewer.transition.TransitionStackDown
import ca.mpreg.webgpuviewer.transition.TransitionStackLeft
import ca.mpreg.webgpuviewer.transition.TransitionStackRight
import ca.mpreg.webgpuviewer.transition.TransitionStackUp
import ca.mpreg.webgpuviewer.viewer.ImagePage
import ca.mpreg.webgpuviewer.viewer.ImageViewerContinuousState
import com.google.android.material.color.MaterialColors
import eu.kanade.domain.manga.model.trimOverride
import eu.kanade.presentation.reader.NextChapterDownloadStatus
import eu.kanade.presentation.reader.nextChapterDownloadStatus
import eu.kanade.presentation.reader.offersDownloadAction
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.loader.CachedPageMissingException
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.userFacingPageError
import eu.kanade.tachiyomi.ui.reader.model.DownloadStream
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.TransitionAnimation
import eu.kanade.tachiyomi.ui.reader.upscale.JaNaiMissingWeightsNotice
import eu.kanade.tachiyomi.ui.reader.upscale.JaNaiPageUpscaler
import eu.kanade.tachiyomi.ui.reader.upscale.JaNaiSourceMetadataHint
import eu.kanade.tachiyomi.ui.reader.upscale.JaNaiUpscaleOutcome
import eu.kanade.tachiyomi.ui.reader.upscale.JaNaiUpscalePolicy
import eu.kanade.tachiyomi.ui.reader.upscale.buildJaNaiPageIdentity
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView.ZoomStartPosition
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.util.system.createReaderThemeContext
import eu.kanade.tachiyomi.util.system.readerBackgroundColor
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.InkCurlWindowState
import tachiyomi.source.local.isLocal
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.TreeSet
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

private const val STREAM_CHUNK = 1 shl 18

/** Longest a streaming feed waits before rechecking that the page is still wanted. */
private const val STREAM_WAIT_MS = 1000L

/** Least time between feeds, so a trickle of small reads decodes and uploads in batches. */
private const val STREAM_BATCH_MS = 33L

/**
 * Narrowest window, in dp, that "When unfolded" shows two pages on: where Android's own layouts
 * go from phone to tablet. A foldable's inner screen is past it, its cover screen well short.
 */
private const val UNFOLDED_MIN_WIDTH_DP = 600

/**
 * Rect of the WebGPU transition page's download button, in destination pixels
 * ([left, top, right, bottom]). The button hangs below the transition's text block: the
 * block's first line baseline sits at [firstLineBaseline], each further line advances
 * [lineHeight] × [textSize], and the button starts a [gap] under the last line's
 * descender ([descender] is negative, so its extent below the baseline is
 * `-descender × textSize`).
 */
internal fun transitionDownloadButtonRect(
    centerX: Float,
    firstLineBaseline: Float,
    lineCount: Int,
    textSize: Float,
    lineHeight: Float,
    descender: Float,
    gap: Float,
    width: Float,
    height: Float,
): FloatArray {
    val lastBaseline = firstLineBaseline + (lineCount - 1).coerceAtLeast(0) * lineHeight * textSize
    val top = lastBaseline - descender * textSize + gap
    return floatArrayOf(centerX - width / 2f, top, centerX + width / 2f, top + height)
}

/**
 * Whether the point ([x], [y]) (destination pixels) falls inside the pill described by
 * [rect] with round end caps of [radius]: the point must lie within [radius] of the
 * segment between the two cap centres, so the bounding rect's corner slivers — visually
 * background — don't count as the button.
 */
internal fun transitionDownloadButtonContains(rect: FloatArray, radius: Float, x: Float, y: Float): Boolean {
    val centerY = (rect[1] + rect[3]) / 2f
    val nearestX = x.coerceIn(rect[0] + radius, rect[2] - radius)
    val dx = x - nearestX
    val dy = y - centerY
    return dx * dx + dy * dy <= radius * radius
}

open class WebGpuViewer(
    val activity: ReaderActivity,
    val isReversed: Boolean,
    val isVertical: Boolean,
    val pager: ImageView = ImageView(activity, isVertical = isVertical, isReversed = isReversed),
) : Viewer {

    open val isContinuous: Boolean = false

    val readerPreferences by lazy { activity.appGraph.readerPreferences }

    private val downloadManager by lazy { activity.appGraph.downloadManager }

    private val basePreferences by lazy { activity.appGraph.basePreferences }

    private val jaNaiUpscaler by lazy { activity.appGraph.jaNaiPageUpscaler }

    private val jaNaiMissingWeightsNotice = JaNaiMissingWeightsNotice()

    private val jaNaiLeaseLock = Any()

    @Volatile
    private var jaNaiViewerLease: JaNaiPageUpscaler.JaNaiViewerToken? = null

    /** Resolved once: render() asks per frame, and createReaderThemeContext builds a Resources. */
    @Volatile
    private var cachedBackgroundColor: Int? = null

    /** Loaded only while the setting is on - see [PageTurnSound]. */
    private var pageTurnSound: PageTurnSound? = null

    /** The once-per-session gate for the stretched-page bubble-zoom notice - see [notifyBubbleZoomDeclined]. */
    private val bubbleZoomDeclineNotice = BubbleZoomDeclineNotice()

    @Volatile
    private var cachedOnBackgroundColor: Int? = null

    protected fun readerBackgroundColor(): Int =
        cachedBackgroundColor ?: activity.baseContext.readerBackgroundColor(config.theme)
            .also { cachedBackgroundColor = it }

    private fun readerOnBackgroundColor(): Int = cachedOnBackgroundColor ?: MaterialColors.getColor(
        activity.createReaderThemeContext(),
        com.google.android.material.R.attr.colorOnBackground,
        Color.WHITE,
    ).also { cachedOnBackgroundColor = it }

    protected val scope = MainScope()

    // Dedicated thread for decode worker to avoid blocking Dispatchers.Default pool
    private val decodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WebGpuViewer-Decode").apply { isDaemon = true }
    }
    private val decodeDispatcher = decodeExecutor.asCoroutineDispatcher()

    // Streaming decodes block on the network.
    private val streamExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WebGpuViewer-Stream").apply { isDaemon = true }
    }
    private val streamDispatcher = streamExecutor.asCoroutineDispatcher()

    // Guards pageCache, decodeQueue, deferredCleanup and chapterPreloadsInFlight.
    private val lock = Object()

    /** Without it the worker parks in [lock].wait() after [destroy], keeping the activity alive. */
    @Volatile
    private var destroyed = false

    private val pageCache = LinkedHashMap<PageKey, ViewerPage>()

    // Processed LIFO - last added is highest priority.
    private val decodeQueue = ArrayDeque<ViewerReaderPage>()

    // Each page's loader.loadPage call, which suspends until cancelled; cancelling drops its
    // still-queued downloads from the loader. Under [lock].
    private val loadJobs = HashMap<PageKey, Job>()

    // Each page's status watcher, from startPageLoad. Under [lock].
    private val watchJobs = HashMap<PageKey, Job>()

    /**
     * Indices of the pages that take a spread to themselves, by chapter - see [spreadStartIndex].
     * Outlives [pageCache]: every page after one of these depends on it, long since evicted.
     */
    private val loneIndices = HashMap<Long?, TreeSet<Int>>()

    /** Chapters [preloadChapterThenRetry] is already waiting on, by id. */
    private val chapterPreloadsInFlight = HashSet<Long?>()

    /**
     * Every page's measured trim by (chapter, index), kept at viewer level like
     * [loneIndices] so a page's trim survives its [ViewerReaderPage] being evicted and
     * recreated - the chapter lock below is derived from these, not from whichever pages
     * happen to still be cached. Under [lock].
     */
    private val measuredTrims = HashMap<Pair<Long?, Int>, Rect>()

    /** The locked trim per chapter - see [lockedTrimFor]. Under [lock]. */
    private val chapterTrimLocks = HashMap<Long?, ChapterTrimLock>()

    /**
     * The breathing guard: one chapter, one trim. A chapter's pages are one scan run, so
     * their margins should sit still - a trim recomputed page by page makes the artwork
     * grow and shrink a few percent per turn ("breathing"). The lock is the element-wise
     * median of the chapter's first [LOCK_SAMPLES] measured pages; once locked, a page
     * whose own trim stays within [LOCK_TOLERANCE] of it is shown with the locked trim,
     * and only a page differing by more replaces the lock (a genuinely different scan -
     * a colour insert, a differently-cropped chapter section). The page that completes
     * the lock shows the locked trim too, and the earlier sample pages still cached are
     * rewritten with it, so the opening never breathes. The locked trim is always
     * clamped per page so it never crops past that page's own measured trim - artwork
     * is never cut. Changes apply at decode time only; nothing ever animates a trim change.
     *
     * Rects are held as fractions of the page size, so one lock serves every page in the
     * chapter even if a page was scanned at a different resolution.
     */
    private class ChapterTrimLock {
        val samples = ArrayList<FloatArray>()
        var locked: FloatArray? = null

        /** True only for the [resolve] call that completed the lock - see [lockedTrimFor]. */
        var justLocked: Boolean = false
            private set

        /**
         * [locked] clamped so it never crops more than [candidate]'s own page measured.
         * Fractions are content-box coordinates (l/t/r/b), so the clamp runs on crop
         * amounts per edge, not on the coordinates themselves: the left/top crops are
         * the coordinates (lesser crop = lesser coordinate), while the right/bottom
         * crops are what is past the coordinate (lesser crop = GREATER coordinate).
         * The result is the union of the two boxes - every bit of the page's own ink
         * survives, and the lock only ever shrinks a crop toward the chapter norm,
         * never enlarges one past this page's own measured trim. A full-bleed page
         * (candidate ≈ the whole page, all crops ≈ 0) therefore comes out untrimmed
         * whatever the lock says.
         */
        fun clampLockedTo(candidate: FloatArray): FloatArray {
            val current = locked ?: return candidate
            return floatArrayOf(
                minOf(current[0], candidate[0]),
                minOf(current[1], candidate[1]),
                maxOf(current[2], candidate[2]),
                maxOf(current[3], candidate[3]),
            )
        }

        /** Offers [candidate] (fractions l/t/r/b); returns the fractions to actually show. */
        fun resolve(candidate: FloatArray): FloatArray {
            justLocked = false
            val current = locked
            if (current == null) {
                samples.add(candidate)
                if (samples.size >= LOCK_SAMPLES) {
                    locked = FloatArray(4) { i ->
                        samples.map { it[i] }.sorted()[samples.size / 2]
                    }
                    justLocked = true
                    // The completing page shows the lock too, not its own candidate:
                    // returning the candidate here would give the opening pages three
                    // different trims and then a jump to the median on the next page.
                    return clampLockedTo(candidate)
                }
                return candidate
            }
            val differs = (0 until 4).any { i ->
                abs(candidate[i] - current[i]) > LOCK_TOLERANCE
            }
            if (differs) {
                locked = candidate
                samples.clear()
                samples.add(candidate)
                return candidate
            }
            return clampLockedTo(candidate)
        }

        companion object {
            const val LOCK_SAMPLES = 3
            const val LOCK_TOLERANCE = 0.25f
        }
    }

    /**
     * Which side of a dual-page spread a [ViewerReaderPage] belongs on - app-level bookkeeping
     * for [getSpreadAnchor]/[buildSpreadPage], independent of the decoded image itself.
     */
    internal enum class SpreadPosition { LEFT, RIGHT, SINGLE }

    /** Above this, an untagged page is a spread already, not half of one. */
    private val wideAspect = 1.2f

    /**
     * Chapters whose spreads are paired one page later than [spreadStartIndex] would - for a
     * chapter whose first page is half of a spread rather than a lone cover. See
     * [toggleSpreadShift].
     */
    private val shiftedChapters = HashSet<Long?>()

    /** How far two untagged pages' aspect ratios may differ and still pair. */
    private val pairAspectTolerance = 0.1f

    private sealed class PageKey {
        data class Reader(val chapterId: Long?, val index: Int) : PageKey()
        data class Transition(val prevId: Long?, val nextId: Long?) : PageKey()
    }

    private fun pageKey(page: ViewerPage): PageKey = when (page) {
        is ViewerReaderPage -> PageKey.Reader(page.page.chapter.chapter.id, page.page.index)
        is ViewerTransitionPage -> PageKey.Transition(page.prevChapter?.chapter?.id, page.nextChapter?.chapter?.id)
        else -> PageKey.Transition(null, null)
    }

    private fun findInCache(key: PageKey): ViewerPage? = pageCache[key]

    protected fun viewerPageFor(imagePage: ImagePage): ViewerPage? = synchronized(lock) {
        pageCache.values.firstOrNull { it.imagePage === imagePage }
    }

    /** Check if a page is in the cache by identity. O(1) via key lookup. */
    private fun pageInCache(page: ViewerPage): Boolean = pageCache[pageKey(page)] === page

    /**
     * Queue a page for decoding if not already queued/loading/decoded.
     * If prioritize=true and page is already queued, moves it to front.
     * Must be called while holding lock.
     */
    private fun queueForDecode(page: ViewerReaderPage, prioritize: Boolean = false) {
        // Already has a decoded image
        if (page.isDecoded) return

        when (page.state) {
            PageState.IDLE -> {
                page.state = PageState.QUEUED
                if (prioritize) {
                    decodeQueue.addLast(page)
                } else {
                    decodeQueue.addFirst(page)
                }
                lock.notify()
            }

            PageState.QUEUED -> {
                if (prioritize && decodeQueue.remove(page)) {
                    decodeQueue.addLast(page)
                }
            }

            PageState.LOADING, PageState.DECODING -> {}
        }
    }

    init {
        scope.launch(decodeDispatcher) {
            try {
                while (!destroyed) {
                    // Popped, vetted and marked under one acquisition - no window for an eviction.
                    val page = synchronized(lock) {
                        while (decodeQueue.isEmpty()) {
                            if (destroyed) return@launch
                            lock.wait()
                        }
                        val candidate = decodeQueue.removeLast()
                        if (pageInCache(candidate) && !candidate.isDecoded) {
                            candidate.apply { state = PageState.DECODING }
                        } else {
                            if (pageInCache(candidate)) candidate.state = PageState.IDLE
                            null
                        }
                    } ?: continue

                    try {
                        decodeReaderPage(page)
                    } catch (e: CancellationException) {
                        // Caught below, the loop would park in wait() on a dead scope.
                        throw e
                    } catch (e: Throwable) {
                        if (e !is Exception && e !is OutOfMemoryError) throw e
                        logcat(LogPriority.ERROR, e) { "decodeReaderPage: ${e.message}" }
                        synchronized(lock) {
                            if (pageInCache(page) && !page.isDecoded && !page.imagePage.destroyed) {
                                val oldImagePage = page.imagePage
                                // Never the raw message: an IOException's text carries a cache path and errno.
                                val errorMessage = userFacingPageError(e)
                                page.imagePage = ErrorPage(errorMessage, page.spreadPosition)
                                page.preview = null
                                page.state = PageState.IDLE
                                cleanupImage(oldImagePage)
                                page.imagePage.invalidate()
                            } else {
                                if (pageInCache(page)) page.state = PageState.IDLE
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // destroy()'s shutdownNow, out of lock.wait().
            } catch (_: CancellationException) {
                // Scope cancelled with the viewer.
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Decode worker died" }
            }
        }
    }

    /**
     * Configuration used by the pager, like allow taps, scale mode on images, page transitions...
     */
    val config = WebGpuConfig(this, scope, readerPreferences)

    // Read from the render and decode threads, via the prevChapter/nextChapter getters.
    @Volatile
    var viewerChapters: ViewerChapters? = null

    val pages: List<ReaderPage>? get() = (currentPage as? ViewerReaderPage)?.page?.chapter?.pages

    @Volatile
    var currentPage: ViewerPage? = null

    /**
     * What a running page turn animates away from, kept out of [evictFarthestPage]'s reach - a
     * jump preloads enough pages to evict it. Replaced by the next turn's rather than cleared.
     */
    @Volatile
    private var pinnedFromPage: ImagePage? = null

    /** True while [pinnedFromPage] is drawing [image], as itself or as a spread side. */
    private fun isPinnedImage(image: ImagePage): Boolean {
        val pinned = pinnedFromPage ?: return false
        if (pinned === image) return true
        return pinned is ImagePage.ImageSpread && (pinned.left === image || pinned.right === image)
    }

    /** True while [pinnedFromPage] is drawing [page]'s image, as itself or as a spread side. */
    private fun isPinned(page: ViewerPage): Boolean = isPinnedImage(page.imagePage)

    /** A fold/unfold refresh is waiting for a page turn to settle - see [onConfigurationChanged]. */
    @Volatile
    private var configurationRefreshPending = false

    /**
     * The surface size [pager.state] reported when [onConfigurationChanged] last fired. The
     * configuration callback runs while that old size is still current - the new one only
     * arrives later, through the surface - so this is the baseline Phase 2 of the refresh
     * waits to see replaced: see [pendingRefitSingles].
     */
    @Volatile
    private var configurationChangeSize: Pair<Int, Int>? = null

    /** A page's transform at record time, kept solely as a change detector - see [pendingRefitSingles]. */
    private data class RecordedTransform(val x: Float, val y: Float, val scale: Float)

    /**
     * Phase 1 of a configuration refresh: the single pages found sitting at home, judged
     * against the still-current old size in [recordAtHomeSingles], each with the transform
     * it had at that moment. The recorded transform is a change detector only - Phase 2
     * ([applyPendingRefit]) compares it against the page's live transform to tell whether
     * the user zoomed or panned in between; it is never used as a fit value, because any
     * value read before the resize is an old-size value. Phase 2 re-fits exactly the
     * recorded pages whose transform is unchanged once the new size lands. An identity
     * map, so two pages can never collapse into one record however equal they look.
     * Guarded by [lock].
     */
    private val pendingRefitSingles = IdentityHashMap<ImagePage.ImageSingle, RecordedTransform>()

    /** The size Phase 1 was judged against; Phase 2 runs only once [pager.state] leaves it. Guarded by [lock]. */
    private var pendingRefitFromSize: Pair<Int, Int>? = null

    /**
     * Re-checks once per frame while a turn is in flight, then applies the deferred refresh.
     * A vsync callback chain, not a watcher: it posts only while a refresh is pending, and
     * stops for good when the turn settles or the viewer is destroyed.
     */
    private val configurationRefreshFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (destroyed || !configurationRefreshPending) return
            if (isTurnInFlight()) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                configurationRefreshPending = false
                applyConfigurationRefresh()
            }
        }
    }

    /**
     * True while a page turn is under the finger or animating: the finger holds it
     * ([ca.mpreg.webgpuviewer.viewer.ImageViewerState.turnHeld]), it sits part-turned
     * (pageOffset), or its settle/turn animation is still running (animationJob).
     */
    private fun isTurnInFlight(): Boolean =
        pager.state.turnHeld || pager.state.pageOffset != 0f || pager.state.animationJob?.isActive == true

    /** Images swapped out while [pinnedFromPage] was still drawing them, i.e. mid page turn. */
    private val deferredCleanup = mutableListOf<ImagePage>()

    /** Cleans up [image], or defers it while [pinnedFromPage] draws it. Call under [lock]. */
    private fun cleanupImage(image: ImagePage) {
        if (isPinnedImage(image)) deferredCleanup.add(image) else image.cleanup()
    }

    /** Releases what [pinnedFromPage] no longer protects. Call under [lock]. */
    private fun flushDeferredCleanup() {
        val iterator = deferredCleanup.iterator()
        while (iterator.hasNext()) {
            val image = iterator.next()
            if (!isPinnedImage(image)) {
                image.cleanup()
                iterator.remove()
            }
        }
    }

    open val preloadAhead = 3
    open val preloadBehind = 2

    /**
     * Everything [preloadPages] reaches, plus slack. Sized exactly, a chapter transition page - or
     * in dual mode a spread partner - evicts a page the next fetch asks for, and it decodes again.
     */
    open val cacheSize get() = 1 + preloadAhead + preloadBehind + if (isDualPageMode()) 3 else 1

    enum class PageState {
        IDLE,
        QUEUED,
        LOADING,
        DECODING,
    }

    /**
     * Evicts the page farthest from reference. Must be called while holding lock.
     *
     * Never evicts [reference], [currentPage] or what [pinnedFromPage] draws. Returns false when
     * nothing was evictable, so a trim loop stops instead of spinning.
     *
     * @param reference The page to use as reference (defaults to currentPage)
     */
    private fun evictFarthestPage(reference: ViewerPage? = null): Boolean {
        val current = reference ?: currentPage ?: return false
        val candidates =
            pageCache.values.filter { it !== current && it !== currentPage && !isPinned(it) }.toMutableSet()
        if (candidates.isEmpty()) return false

        // Read once - the getter measures the viewport.
        val reach = cacheSize

        fun findNext(page: ViewerPage): ViewerPage? = when (page) {
            is ViewerReaderPage -> {
                val chapterId = page.page.chapter.chapter.id
                val nextIndex = page.page.index + 1
                candidates.find {
                    it is ViewerReaderPage && it.page.chapter.chapter.id == chapterId && it.page.index == nextIndex
                } ?: candidates.find { it is ViewerTransitionPage && it.prevChapter?.chapter?.id == chapterId }
                    ?: page.nextChapter?.chapter?.id?.let { nextChapterId ->
                        candidates.find {
                            it is ViewerReaderPage && it.page.chapter.chapter.id == nextChapterId && it.page.index == 0
                        }
                    }
            }

            is ViewerTransitionPage -> {
                val nextChapterId = page.nextChapter?.chapter?.id
                candidates.find {
                    it is ViewerReaderPage && it.page.chapter.chapter.id == nextChapterId && it.page.index == 0
                }
            }

            else -> null
        }

        fun findPrev(page: ViewerPage): ViewerPage? = when (page) {
            is ViewerReaderPage -> {
                val chapterId = page.page.chapter.chapter.id
                val prevIndex = page.page.index - 1
                candidates.find {
                    it is ViewerReaderPage && it.page.chapter.chapter.id == chapterId && it.page.index == prevIndex
                } ?: candidates.find { it is ViewerTransitionPage && it.nextChapter?.chapter?.id == chapterId }
                    ?: page.prevChapter?.let { prevChapter ->
                        prevChapter.pages?.lastIndex?.let { lastIndex ->
                            candidates.find {
                                it is ViewerReaderPage && it.page.chapter.chapter.id == prevChapter.chapter.id &&
                                    it.page.index == lastIndex
                            }
                        }
                    }
            }

            is ViewerTransitionPage -> {
                val prevChapterId = page.prevChapter?.chapter?.id
                page.prevChapter?.pages?.lastIndex?.let { lastIndex ->
                    candidates.find {
                        it is ViewerReaderPage && it.page.chapter.chapter.id == prevChapterId &&
                            it.page.index == lastIndex
                    }
                }
            }

            else -> null
        }

        var farthest: ViewerPage? = null
        var forward: ViewerPage? = current
        var backward: ViewerPage? = current

        for (i in 0 until reach) {
            if (candidates.isEmpty()) break
            forward = forward?.let { findNext(it) }
            backward = backward?.let { findPrev(it) }
            if (forward == null && backward == null) break
            if (forward != null && candidates.remove(forward)) farthest = forward
            if (backward != null && candidates.remove(backward)) farthest = backward
        }

        val toRemove = candidates.firstOrNull() ?: farthest ?: return false

        pageCache.remove(pageKey(toRemove))
        decodeQueue.remove(toRemove)
        toRemove.state = PageState.IDLE
        // Through the pin: a decode that swapped this page's image leaves its spread unguarded.
        (toRemove as? ViewerReaderPage)?.spreadPage?.let(::cleanupImage)
        cleanupImage(toRemove.imagePage)
        return true
    }

    /**
     * Gets or creates a page. Thread-safe.
     * @param referencePage The page to use as reference for eviction (defaults to currentPage)
     */
    fun getPage(page: ReaderPage, referencePage: ViewerPage? = null): ViewerPage {
        val key = PageKey.Reader(page.chapter.chapter.id, page.index)
        return synchronized(lock) {
            findInCache(key) ?: ViewerReaderPage(page).also { newPage ->
                pageCache[key] = newPage
                val limit = cacheSize
                while (pageCache.size > limit) {
                    if (!evictFarthestPage(referencePage ?: newPage)) break
                }
            }
        }
    }

    fun getPage(
        prevChapter: ReaderChapter?,
        nextChapter: ReaderChapter?,
        referencePage: ViewerPage? = null,
    ): ViewerPage {
        val key = PageKey.Transition(prevChapter?.chapter?.id, nextChapter?.chapter?.id)
        return synchronized(lock) {
            findInCache(key) ?: ViewerTransitionPage(prevChapter, nextChapter).also { newPage ->
                pageCache[key] = newPage
                val limit = cacheSize
                while (pageCache.size > limit) {
                    if (!evictFarthestPage(referencePage ?: newPage)) break
                }
            }
        }
    }

    /**
     * Kicks off loading [chapter] and, once its pages actually show up, re-runs
     * [preloadPages] from the current page - [ReaderActivity]'s viewModel.preload isn't
     * guaranteed to have finished loading by the time it returns, so a single immediate
     * retry can race it and silently never queue the adjacent chapter's edge page for
     * decode. Gives up after 5 seconds if the chapter never finishes loading.
     */
    private fun preloadChapterThenRetry(chapter: ReaderChapter) {
        // fetchPage reaches prev/next per frame - unguarded, each frame starts another 5s poll.
        val chapterId = chapter.chapter.id
        synchronized(lock) {
            if (!chapterPreloadsInFlight.add(chapterId)) return
        }

        scope.launch(Dispatchers.IO) {
            try {
                activity.viewModel.preload(chapter)
                repeat(25) {
                    if (chapter.state is ReaderChapter.State.Loaded) {
                        currentPage?.let { preloadPages(it) }
                        return@launch
                    }
                    delay(200.milliseconds)
                }
            } finally {
                synchronized(lock) { chapterPreloadsInFlight.remove(chapterId) }
            }
        }
    }

    inner class ErrorPage internal constructor(
        message: String,
        private val spreadPosition: SpreadPosition = SpreadPosition.SINGLE,
    ) : ImagePage.Render(0, 0) {
        override val width: Int
            get() = viewportPageWidth(spreadPosition != SpreadPosition.SINGLE)
        override val height: Int
            get() = pager.state.height

        init {
            minScale = 1f
            maxScale = 1f
            homeScale = 1f
        }

        var message: String = message
            set(value) {
                field = value
                invalidate()
            }

        override val backgroundColor: Int = readerBackgroundColor()

        override fun render(dst: GPUTexture, x: Float, y: Float, scale: Float) {
            val padding = with(pager.state.density) { 24.dp.toPx() }
            val size = scale * with(pager.state.density) { 16.dp.toPx() }

            val cx = dst.width * (0.5f + scale * x)
            val cy = dst.height * (0.5f + scale * y)

            text(
                dst,
                activity.baseContext,
                FontFamily.Default,
                message,
                cx,
                cy,
                size,
                color = readerOnBackgroundColor(),
                align = TextAlign.Center,
                maxWidth = dst.width - 2f * padding,
            )
        }
    }

    inner class ProgressPage(foregroundColor: Int = readerOnBackgroundColor()) : ImagePage.Render(0, 0) {
        override val width: Int
            get() = viewportPageWidth(isDualPageMode())
        override val height: Int
            get() = pager.state.height

        init {
            minScale = 1f
            maxScale = 1f
            homeScale = 1f
        }

        @Volatile
        private var progressValue: Float = 0f
        private var progressJob: Job? = null
        var progress: Float
            get() = progressValue
            set(value) {
                val target = value.fastCoerceIn(0f, 1f)
                synchronized(this) {
                    progressJob?.cancel()
                    progressJob = null

                    if (destroyed || progressValue == target) return

                    val scope = scope ?: run {
                        progressValue = target
                        invalidate()
                        return
                    }

                    val start = progressValue
                    progressJob = scope.launch {
                        animate(
                            start,
                            target,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        ) { current, _ ->
                            progressValue = current
                            invalidate()
                        }
                    }
                }
            }

        override fun cleanup() {
            super.cleanup()
            synchronized(this) {
                progressJob?.cancel()
                progressJob = null
            }
        }

        var foregroundColor: Int = foregroundColor
            set(value) {
                field = value
                invalidate()
            }

        override val backgroundColor: Int = readerBackgroundColor()

        override fun render(dst: GPUTexture, x: Float, y: Float, scale: Float) {
            // Its own footprint, so the page carries its background wherever a transition puts it.
            fillPage(dst, x, y, scale, backgroundColor)

            val cx = dst.width * (0.5f + scale * x)
            val cy = dst.height * (0.5f + scale * y)

            val full = min(width, height) * 0.25f * scale

            circle(cx, cy, full / 2f, 0xAAAAAAAA.toInt())

            val diameter = full * progress.fastCoerceIn(0f, 1f)
            if (diameter > 0) {
                circle(cx, cy, diameter / 2f, foregroundColor)
            }
        }
    }

    inner class TransitionPage(val prevChapter: ReaderChapter?, val nextChapter: ReaderChapter?) :
        ImagePage.Render(0, 0) {
        /** Square, and never a spread side - [buildSpreadPage] hands it back whole. */
        override val width: Int
            get() = min(pager.state.width, pager.state.height)
        override val height: Int
            get() = width

        init {
            minScale = 1f
            maxScale = 1f
            homeScale = 1f
        }

        override val backgroundColor: Int = readerBackgroundColor()

        /**
         * The download button's rect from the latest render, in destination pixels
         * ([left, top, right, bottom]), plus the size of the destination it was drawn
         * into — taps arrive as view fractions, so the hit test converts through that
         * size. Null whenever the button isn't on screen. Written on the render thread,
         * read on the UI thread.
         */
        @Volatile
        private var downloadButtonRect: FloatArray? = null

        @Volatile
        private var downloadButtonDstWidth: Int = 0

        @Volatile
        private var downloadButtonDstHeight: Int = 0

        override fun render(dst: GPUTexture, x: Float, y: Float, scale: Float) {
            // Its own footprint, so the page carries its background wherever a transition puts it.
            fillPage(dst, x, y, scale, backgroundColor)

            val status = nextChapter?.chapter?.let { nextChapterStatus(it) }

            val lines: MutableList<String> = mutableListOf()
            prevChapter?.chapter?.let { chapter -> lines.add("Previous: " + chapter.name) }
            nextChapter?.chapter?.let { chapter ->
                lines.add("Next: " + chapter.name)
                status?.let { lines.add(nextChapterStatusLine(it)) }
            }

            val text = lines.joinToString("\n")

            val padding = with(pager.state.density) { 24.dp.toPx() }
            val size = scale * with(pager.state.density) { 16.dp.toPx() }

            val cx = dst.width * (0.5f + scale * x)
            val cy = dst.height * (0.5f + scale * y)

            text(
                dst,
                activity.baseContext,
                FontFamily.Default,
                text,
                cx,
                cy,
                size,
                readerOnBackgroundColor(),
                align = TextAlign.Center,
                maxWidth = dst.width - 2f * padding,
            )

            drawDownloadButton(dst, cx, cy, scale, size, lines.size, status)
        }

        /**
         * Below the status text, the stay-and-download button — drawn (and its tap rect
         * recorded) only while the next chapter is not downloaded, mirroring the Compose
         * transition's button. The continuous viewer scrolls straight through its
         * transition pages rather than resting on one, so the button belongs to the
         * paged viewer only.
         */
        private fun drawDownloadButton(
            dst: GPUTexture,
            cx: Float,
            cy: Float,
            scale: Float,
            textSize: Float,
            lineCount: Int,
            status: NextChapterDownloadStatus?,
        ) {
            if (isContinuous || status == null || !status.offersDownloadAction()) {
                downloadButtonRect = null
                return
            }

            val context = activity.baseContext
            val font = Font.forFamily(context, FontFamily.Default)
            val density = pager.state.density
            val buttonHeight = scale * with(density) { 44.dp.toPx() }
            val buttonWidth = min(
                scale * width - 2f * with(density) { 24.dp.toPx() },
                scale * with(density) { 320.dp.toPx() },
            ).coerceAtLeast(buttonHeight)

            val rect = transitionDownloadButtonRect(
                centerX = cx,
                firstLineBaseline = cy,
                lineCount = lineCount,
                textSize = textSize,
                lineHeight = font.lineHeight,
                descender = font.descender,
                gap = scale * with(density) { 20.dp.toPx() },
                width = buttonWidth,
                height = buttonHeight,
            )
            downloadButtonRect = rect
            downloadButtonDstWidth = dst.width
            downloadButtonDstHeight = dst.height

            val fill = readerOnBackgroundColor()
            val centerYPx = (rect[1] + rect[3]) / 2f
            val radiusPx = buttonHeight / 2f
            // A pill: a rect between two round end caps. rect() draws in destination
            // fractions; circle() in destination pixels.
            rect(
                (rect[0] + radiusPx) / dst.width,
                rect[1] / dst.height,
                (rect[2] - radiusPx) / dst.width,
                rect[3] / dst.height,
                fill,
            )
            circle(cx - buttonWidth / 2f + radiusPx, centerYPx, radiusPx, fill)
            circle(cx + buttonWidth / 2f - radiusPx, centerYPx, radiusPx, fill)

            text(
                dst,
                context,
                FontFamily.Default,
                context.stringResource(MR.strings.transition_download_next_chapter),
                cx,
                centerYPx + (font.ascender + font.descender) / 2f * textSize,
                textSize,
                backgroundColor,
                align = TextAlign.Center,
                maxWidth = buttonWidth - 2f * scale * with(density) { 16.dp.toPx() },
            )
        }

        /** The chapter a tap at ([x], [y]) (view fractions) on the button downloads, or null. */
        fun downloadTargetAt(x: Float, y: Float): ReaderChapter? {
            val rect = downloadButtonRect ?: return null
            val target = nextChapter ?: return null
            val radius = (rect[3] - rect[1]) / 2f
            val hit = transitionDownloadButtonContains(
                rect = rect,
                radius = radius,
                x = x * downloadButtonDstWidth,
                y = y * downloadButtonDstHeight,
            )
            return if (hit) target else null
        }

        /**
         * The next chapter's download status, from sync sources only (the queue snapshot
         * and the download cache) so render() never blocks.
         */
        private fun nextChapterStatus(chapter: Chapter): NextChapterDownloadStatus {
            val manga = activity.viewModel.state.value.manga
            val queued = downloadManager.queueState.value.find { it.chapter.id == chapter.id }
            return nextChapterDownloadStatus(
                isDownloaded = manga != null &&
                    (
                        manga.isLocal() ||
                            downloadManager.isChapterDownloaded(
                                chapterName = chapter.name,
                                chapterScanlator = chapter.scanlator,
                                chapterUrl = chapter.url,
                                mangaTitle = manga.remoteTitle,
                                sourceId = manga.source,
                            )
                        ),
                queuedState = queued?.status,
                progress = (queued?.progress ?: 0) / 100f,
            )
        }

        /** [status] as the one plain line drawn under the chapter names. */
        private fun nextChapterStatusLine(status: NextChapterDownloadStatus): String {
            val context = activity.baseContext
            return when (status) {
                NextChapterDownloadStatus.Downloaded ->
                    context.stringResource(MR.strings.transition_next_downloaded)
                is NextChapterDownloadStatus.Downloading ->
                    context.stringResource(MR.strings.transition_next_downloading, status.progressPercent)
                NextChapterDownloadStatus.Queued ->
                    context.stringResource(MR.strings.transition_next_in_queue)
                NextChapterDownloadStatus.NotDownloaded ->
                    context.stringResource(MR.strings.transition_next_not_downloaded)
            }
        }
    }

    abstract class ViewerPage {
        abstract val prevChapter: ReaderChapter?
        abstract val nextChapter: ReaderChapter?
        abstract val prev: ViewerPage?
        abstract val next: ViewerPage?

        @Volatile
        var state: PageState = PageState.IDLE

        @Volatile
        open var imagePage: ImagePage = ImagePage.Dummy(400, 400)

        open val isDecoded = true
    }

    inner class ViewerTransitionPage(
        override val prevChapter: ReaderChapter?,
        override val nextChapter: ReaderChapter?,
    ) : ViewerPage() {
        override var imagePage: ImagePage = TransitionPage(prevChapter, nextChapter)

        override val prev: ViewerPage?
            get() = prevChapter?.pages?.lastOrNull()?.let { getPage(it, currentPage) }

        override val next: ViewerPage?
            get() = nextChapter?.pages?.firstOrNull()?.let { getPage(it, currentPage) }
    }

    inner class ViewerReaderPage(val page: ReaderPage) : ViewerPage() {
        /** Cached spread ImagePage when this page is the anchor of a dual-page spread */
        var spreadPage: ImagePage.ImageSpread? = null

        /** The side the file names, or null for none. Never a value merely derived from the index. */
        @Volatile
        internal var taggedSpreadPosition: SpreadPosition? = null

        /**
         * The decoded image's shape, or null while this page is still a placeholder.
         *
         * Deliberately the UNTRIMMED shape: pairing ([canPairShapes]) and lone-spread
         * detection ([standsAlone]) must judge the sheet as scanned, never the trimmed
         * result - letting trim feed either would re-pair a chapter differently depending
         * on a display setting, and a heavily trimmed pair could stop pairing at all.
         */
        internal val aspectRatio: Float?
            get() = (imagePage as? ImagePage.ImageSingle)?.let {
                val height = it.height
                if (it.isDecoded && height > 0) it.width.toFloat() / height else null
            }

        /**
         * This page's measured trim, exactly as its own pixels gave it - before the
         * chapter lock (see [lockedTrimFor]) rewrites what is actually shown. Null until
         * the page has decoded with trim on, and for a page trim must leave alone.
         */
        @Volatile
        internal var measuredTrim: Rect? = null

        /**
         * Which half of a spread this page is on - derived until the file tags it. Without that a
         * still-loading page stays SINGLE, never pairs, and its ring draws mid-screen; deriving it
         * live also re-decides it on a rotation in or out of dual mode.
         *
         * Untagged goes by [wideAspect] first, then [derivedSpreadPosition].
         */
        internal val spreadPosition: SpreadPosition
            get() {
                taggedSpreadPosition?.let { return it }
                if (standsAlone) return SpreadPosition.SINGLE
                return derivedSpreadPosition(page)
            }

        /** True when nothing may share this page's spread - it is one already. */
        internal val standsAlone: Boolean
            get() = taggedSpreadPosition == SpreadPosition.SINGLE || (aspectRatio ?: 0f) > wideAspect

        override var imagePage: ImagePage = ProgressPage()

        /** So a download streams once; weak, as it holds the whole download. Under [lock]. */
        internal var streamedFrom: WeakReference<DownloadStream>? = null

        /** A streaming decode owns the page. Under [lock]. */
        internal var streaming = false

        /** Not counted by [isDecoded]. */
        @Volatile
        internal var preview: ImagePage? = null

        override val isDecoded
            get() = imagePage.let { it !== preview && (it as? ImagePage.ImageSingle)?.isDecoded == true }

        override val prevChapter: ReaderChapter?
            get() = when (page.chapter) {
                viewerChapters?.currChapter -> viewerChapters?.prevChapter
                viewerChapters?.nextChapter -> viewerChapters?.currChapter
                else -> null
            }

        override val nextChapter: ReaderChapter?
            get() = when (page.chapter) {
                viewerChapters?.currChapter -> viewerChapters?.nextChapter
                viewerChapters?.prevChapter -> viewerChapters?.currChapter
                else -> null
            }

        override val prev: ViewerPage?
            get() = page.chapter.pages?.let { pages ->
                pages.getOrNull(page.index - 1)?.let { getPage(it, currentPage) } ?: run {
                    val prevChapter = prevChapter ?: return@run getPage(null, page.chapter, currentPage)

                    if (prevChapter.state !is ReaderChapter.State.Loaded) {
                        preloadChapterThenRetry(prevChapter)
                    }

                    if (config.alwaysShowChapterTransition) {
                        getPage(prevChapter, page.chapter, currentPage)
                    } else {
                        prevChapter.pages?.lastOrNull()?.let { getPage(it, currentPage) }
                    }
                }
            }

        override val next: ViewerPage?
            get() = page.chapter.pages?.let { pages ->
                pages.getOrNull(page.index + 1)?.let { getPage(it, currentPage) } ?: run {
                    val nextChapter = nextChapter ?: return@run getPage(page.chapter, null, currentPage)

                    if (nextChapter.state !is ReaderChapter.State.Loaded) {
                        preloadChapterThenRetry(nextChapter)
                    }

                    if (config.alwaysShowChapterTransition) {
                        getPage(page.chapter, nextChapter, currentPage)
                    } else {
                        nextChapter.pages?.firstOrNull()?.let { getPage(it, currentPage) }
                    }
                }
            }
    }

    /** Read live: these pages are built before the surface has a size, and outlive a rotation. */
    private fun viewportPageWidth(half: Boolean): Int = if (half) pager.state.width / 2 else pager.state.width

    @Volatile
    private var foldState: ReaderFoldState = ReaderFoldState.Flat

    /**
     * Receives live [androidx.window.layout.FoldingFeature] updates from [ReaderActivity].
     * Only triggers a configuration refresh (which already defers mid-turn via [isTurnInFlight])
     * when the effective dual-page decision actually changes.
     */
    fun onFoldStateChanged(newState: ReaderFoldState) {
        if (destroyed || newState == foldState) return
        val wasDual = isDualPageMode()
        foldState = newState
        ca.mpreg.webgpuviewer.transition.TransitionCurl.physicalHingeSpineX =
            ReaderAdaptivePolicy.normalizedHingeX(newState, pager.state.width)
        val isNowDual = isDualPageMode()
        if (wasDual != isNowDual) {
            onConfigurationChanged()
        }
    }

    /**
     * Check if dual page mode is currently active based on config, view dimensions, and live
     * foldable posture/hinge state. Dual page is never active for continuous (scrolling) viewers.
     */
    fun isDualPageMode(): Boolean {
        return ReaderAdaptivePolicy.shouldUseDualPage(
            mode = config.dualPageView,
            isContinuous = isContinuous,
            surfaceWidthPx = pager.state.width,
            surfaceHeightPx = pager.state.height,
            density = activity.resources.displayMetrics.density,
            fallbackScreenWidthDp = activity.resources.configuration.screenWidthDp,
            foldState = foldState,
        )
    }

    /**
     * The activity survived a fold/unfold (it declares configChanges for it), so this viewer -
     * and with it the current page, its scroll/zoom state and the [loneIndices]/[shiftedChapters]
     * pairing state - is still the live one. The surface resizes on its own and [isDualPageMode]
     * reads its width live, so spreads re-pair on the next frame; what remains is dropping the
     * size-specific state built for the old surface: cached spread compositions, single pages'
     * cached fit, and transition renders, and the decode/download queues, which [preloadPages] resets via [resetQueues] so
     * queued pages are re-asked for (and decode) in the new size's window and order. Decoded
     * pages are capped at the device's maximum window size rather than the size of any one
     * fold state (see [displayCap]), so the fold never needs one bigger and they are kept
     * as they are.
     *
     * Mid-turn this must not yank the page out from under the finger, so while a turn is in
     * flight the refresh is deferred until it settles - see
     * [configurationRefreshFrameCallback]. Nothing here touches [loneIndices] or
     * [shiftedChapters]: the pairing a wide page established survives the fold.
     */
    fun onConfigurationChanged() {
        if (destroyed) return
        // Still the old size here - the surface delivers the new one later. Phase 2 of the
        // refresh compares against this to tell whether that delivery already happened.
        configurationChangeSize = pager.state.width to pager.state.height
        // Phase 1 of the single-page re-fit, recorded here - not in the refresh below -
        // so the at-home judgement and the transform snapshot belong to this moment,
        // while the state still holds the old size. On the mid-turn path the refresh
        // itself is deferred until the turn settles, but the record must not wait with
        // it: by then the resize may already have landed, and judging at home against
        // the new size (or snapshotting a post-resize transform) would misclassify the
        // very pages this record exists to protect. The re-fit itself is Phase 2 - see
        // [applyPendingRefit].
        synchronized(lock) { recordAtHomeSinglesLocked() }
        if (isTurnInFlight()) {
            if (!configurationRefreshPending) {
                configurationRefreshPending = true
                Choreographer.getInstance().postFrameCallback(configurationRefreshFrameCallback)
            }
            return
        }
        applyConfigurationRefresh()
    }

    /** [onConfigurationChanged] with no turn in flight. */
    private fun applyConfigurationRefresh() {
        if (destroyed) return
        val current = currentPage
        synchronized(lock) {
            for (cached in pageCache.values) {
                val reader = cached as? ViewerReaderPage ?: continue
                reader.spreadPage?.let(::cleanupImage)
                reader.spreadPage = null
            }
        }
        Transition.invalidateCache()
        if (current != null) {
            // resetQueues(window) runs inside, over the current page's preload window.
            preloadPages(current)
        }
        pager.state.invalidate()
        // The deferred path can reach here after the surface already resized - then the
        // new size is in place and Phase 2 need not wait for a resize that already came.
        applyPendingRefit()
    }

    /**
     * Phase 1 of the single-page re-fit, called under [lock] from [onConfigurationChanged]
     * itself, before any mid-turn deferral of the refresh.
     *
     * A spread rebuilds at the new size on the next frame, but a single page's fit lives in
     * its cached home fields, sized for the old surface - left alone it would render at the
     * old fit indefinitely, double-tap home included. Those fields can only be rebuilt once
     * the new size exists, and the configuration callback fires while [pager.state] still
     * holds the old one, so all that happens here is recording which cached singles are
     * sitting at home, judged against that still-current old size, together with each one's
     * current transform. That transform is recorded solely as a change detector for
     * Phase 2: it is an old-size value like any other and must never be used as a fit
     * value, the very thing being fixed. Repeated configuration changes before the resize
     * simply re-judge and refresh the same record. The continuous viewer's strip lays its
     * pages out itself, so it records nothing.
     */
    private fun recordAtHomeSinglesLocked() {
        pendingRefitFromSize = configurationChangeSize ?: (pager.state.width to pager.state.height)
        if (isContinuous) return
        for (cached in pageCache.values) {
            val reader = cached as? ViewerReaderPage ?: continue
            val single = reader.imagePage as? ImagePage.ImageSingle ?: continue
            if (single is ImagePage.ImageSpread || !single.atHome) continue
            pendingRefitSingles[single] = RecordedTransform(single.x, single.y, single.scale)
        }
    }

    /**
     * Phase 2 of the single-page re-fit: reset and re-fit the singles Phase 1 recorded, now
     * that [pager.state] holds the new size. Runs from
     * [ca.mpreg.webgpuviewer.viewer.ImageViewerState.onResized] - the
     * same lazy point where spreads re-pair, as [isDualPageMode] reads the live size - or
     * straight from [applyConfigurationRefresh] when the resize beat a deferred refresh
     * to it. Until the size actually differs from the one Phase 1 was judged against this
     * is a no-op and the record stands; a resize that changes nothing likewise leaves it
     * standing for the real one. With nothing recorded there is nothing to do.
     */
    private fun applyPendingRefit() {
        if (destroyed) return
        synchronized(lock) {
            if (pendingRefitSingles.isEmpty()) return
            val fromSize = pendingRefitFromSize
            if (fromSize != null &&
                pager.state.width == fromSize.first && pager.state.height == fromSize.second
            ) {
                return
            }
            val recorded = pendingRefitSingles.entries.map { it.key to it.value }
            pendingRefitSingles.clear()
            pendingRefitFromSize = null
            for ((single, transform) in recorded) {
                // Zoomed or panned since Phase 1 recorded it: its transform is the user's
                // now, and preserving it is the point of surviving the fold. The recorded
                // transform is the only yardstick - the live at-home predicate must NOT be
                // re-judged here: for the default fit modes homeScale is a sentinel whose
                // getter already recomputes from the new size, so a page that was at home
                // at record time can read as away from home now and would be skipped for
                // good, the record already being drained. The recorded floats were copied
                // verbatim, so an untouched page still matches them exactly and any real
                // zoom or pan moves at least one of them - an exact comparison, no
                // tolerance.
                if (single.x != transform.x || single.y != transform.y ||
                    single.scale != transform.scale
                ) {
                    continue
                }
                // [rehome] semantics, applied instantly rather than animated, against the
                // new size: the sentinel resets make the home getters recompute from it.
                single.parent = pager.state
                single.homeScale = -1f
                single.homeStretchY = 1f
                single.minScale = 0f
                single.homeX = 0f
                single.homeY = 0f
                single.x = single.homeX
                single.y = single.homeY
                single.scale = single.homeScale
                if (!applyWideZoomIfNeeded(single)) applyFitModeAnchor(single)
            }
        }
        pager.state.invalidate()
    }

    /** The half a spread opens on: right reading right-to-left, left otherwise. */
    private val anchorPosition get() = if (isReversed) SpreadPosition.RIGHT else SpreadPosition.LEFT

    private val partnerPosition get() = if (isReversed) SpreadPosition.LEFT else SpreadPosition.RIGHT

    /**
     * Which half a page falls on when nothing tags the file: alternating from its spread's start,
     * anchor then partner. SINGLE outside dual page mode, so nothing pairs while one page fills
     * the viewer.
     */
    private fun derivedSpreadPosition(page: ReaderPage): SpreadPosition {
        if (!isDualPageMode()) return SpreadPosition.SINGLE
        val offset = page.index - spreadStartIndex(page.chapter.chapter.id, page.index)
        return if (offset >= 0 && offset % 2 == 0) anchorPosition else partnerPosition
    }

    /**
     * Where the spread holding [index] starts: just past the last page before it that took one to
     * itself, so the page after a detected spread opens the next one instead of inheriting a parity
     * that page broke. Defaults to 1 - page 0 is the cover, and pairs with nothing.
     */
    private fun spreadStartIndex(chapterId: Long?, index: Int): Int {
        val shift = if (chapterId in shiftedChapters) 1 else 0
        val lone = synchronized(lock) { loneIndices[chapterId]?.lower(index) } ?: return 1 + shift
        return lone + 1 + shift
    }

    /** Whether the current chapter's spreads are shifted - see [toggleSpreadShift]. */
    fun isSpreadShifted(): Boolean =
        (currentPage as? ViewerReaderPage)?.page?.chapter?.chapter?.id in shiftedChapters

    /**
     * Pairs the current chapter's pages the other way round, for one whose pages don't line up
     * into spreads as the page order suggests. Returns the new state. The chapter's spreads are
     * rebuilt from the pages already loaded; nothing decodes again.
     */
    fun toggleSpreadShift(): Boolean {
        val chapterId = (currentPage as? ViewerReaderPage)?.page?.chapter?.chapter?.id ?: return false
        val shifted = synchronized(lock) {
            val now = if (chapterId in shiftedChapters) {
                shiftedChapters.remove(chapterId)
                false
            } else {
                shiftedChapters.add(chapterId)
                true
            }
            for (cached in pageCache.values) {
                val reader = cached as? ViewerReaderPage ?: continue
                if (reader.page.chapter.chapter.id != chapterId) continue
                reader.spreadPage?.let(::cleanupImage)
                reader.spreadPage = null
            }
            now
        }
        Transition.invalidateCache()
        pager.state.invalidate()
        return shifted
    }

    /**
     * The trim this viewer should apply right now. Resolution order: the continuous
     * viewer keeps its own Boolean path; a series' own override wins over everything;
     * then the global preference - except on the cover screen (a window narrower than
     * [UNFOLDED_MIN_WIDTH_DP], the same line dual-page mode draws), where the default
     * is Off whatever the global choice says. An explicit per-series choice still wins
     * there: Bryan picked it for that series on purpose.
     */
    internal fun effectiveTrimMode(): ReaderPreferences.TrimMode {
        if (isContinuous) {
            return if (config.imageCropBorders) {
                ReaderPreferences.TrimMode.SAFE
            } else {
                ReaderPreferences.TrimMode.OFF
            }
        }
        activity.viewModel.state.value.manga?.trimOverride?.mode?.let { return it }
        val width = pager.state.width
        val widthDp = if (width > 0) {
            width / activity.resources.displayMetrics.density
        } else {
            activity.resources.configuration.screenWidthDp.toFloat()
        }
        if (widthDp < UNFOLDED_MIN_WIDTH_DP) return ReaderPreferences.TrimMode.OFF
        return config.trimMode
    }

    /**
     * Runs [page]'s freshly measured trim through the chapter breathing guard and caches
     * it: sets [ViewerReaderPage.measuredTrim], records it in [measuredTrims], and
     * returns the trim to actually show (the chapter's locked trim, scaled to this page),
     * or null to show the page untrimmed. Must hold [lock].
     */
    private fun lockedTrimFor(page: ViewerReaderPage, image: Image): Rect? {
        val measured = image.trim ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return measured
        // A source page that is itself a whole spread is never cropped in dual mode:
        // cutting into it would eat the far page's art. It keeps its measured trim in
        // single mode, where it is simply a wide page. Judged from the image itself -
        // the page's own shape getters still see the placeholder at decode time, and
        // the judgement is the untrimmed aspect, as [ViewerReaderPage.standsAlone] makes.
        val isSpreadItself = page.taggedSpreadPosition == SpreadPosition.SINGLE ||
            width.toFloat() / height > wideAspect
        if (isDualPageMode() && isSpreadItself) {
            page.measuredTrim = null
            return null
        }
        page.measuredTrim = Rect(measured)
        val chapterId = page.page.chapter.chapter.id
        measuredTrims[chapterId to page.page.index] = Rect(measured)
        val candidate = floatArrayOf(
            measured.left.toFloat() / width,
            measured.top.toFloat() / height,
            measured.right.toFloat() / width,
            measured.bottom.toFloat() / height,
        )
        val trimLock = chapterTrimLocks.getOrPut(chapterId) { ChapterTrimLock() }
        val shown = trimLock.resolve(candidate)
        if (trimLock.justLocked) {
            // The pages that supplied the earlier samples already had their own
            // candidate assigned as Image.trim in buildPage - rewrite them with the
            // lock (clamped to each page's own measured trim, as resolve does) so the
            // whole opening shows the one locked trim instead of three sample trims.
            reapplyLockedTrim(trimLock, chapterId, except = page)
        }
        return Rect(
            (shown[0] * width).roundToInt(),
            (shown[1] * height).roundToInt(),
            (shown[2] * width).roundToInt(),
            (shown[3] * height).roundToInt(),
        )
    }

    /**
     * Re-applies a just-completed chapter [lock] to the earlier sample pages still in
     * [pageCache]: each cached page of the chapter with a [ViewerReaderPage.measuredTrim]
     * gets its [Image.trim] rewritten to the lock clamped against its own measured trim
     * (see [ChapterTrimLock.clampLockedTo]), scaled to that page's own size. Pages no
     * longer cached need nothing - if one is decoded again it resolves against the
     * finished lock. Must hold [lock] (the viewer lock; [trimLock] is the trim lock).
     */
    private fun reapplyLockedTrim(trimLock: ChapterTrimLock, chapterId: Long?, except: ViewerReaderPage) {
        if (trimLock.locked == null) return
        for (cached in pageCache.values) {
            val reader = cached as? ViewerReaderPage ?: continue
            if (reader === except) continue
            if (reader.page.chapter.chapter.id != chapterId) continue
            val own = reader.measuredTrim ?: continue
            val image = (reader.imagePage as? ImagePage.ImageSingle)?.image ?: continue
            if (image.width <= 0 || image.height <= 0) continue
            val ownFractions = floatArrayOf(
                own.left.toFloat() / image.width,
                own.top.toFloat() / image.height,
                own.right.toFloat() / image.width,
                own.bottom.toFloat() / image.height,
            )
            val applied = trimLock.clampLockedTo(ownFractions)
            image.trim = Rect(
                (applied[0] * image.width).roundToInt(),
                (applied[1] * image.height).roundToInt(),
                (applied[2] * image.width).roundToInt(),
                (applied[3] * image.height).roundToInt(),
            )
        }
        pager.state.invalidate()
    }

    /** Registers whether [page] stands alone, for [spreadStartIndex]. Must hold [lock]. */
    private fun noteIfLone(page: ViewerReaderPage) {
        val indices = loneIndices.getOrPut(page.page.chapter.chapter.id) { TreeSet() }
        if (page.standsAlone) indices.add(page.page.index) else indices.remove(page.page.index)
    }

    /**
     * Whether these two may share a spread, beyond their positions agreeing. Both tagged is taken
     * as read; a pair resting on page order needs the same shape - halves of one sheet scan alike.
     * Undecoded pairs anyway, or a loading page draws its ring mid-screen.
     */
    private fun canPairShapes(anchor: ViewerReaderPage, partner: ViewerReaderPage): Boolean {
        if (anchor.taggedSpreadPosition != null && partner.taggedSpreadPosition != null) return true
        val a = anchor.aspectRatio ?: return true
        val b = partner.aspectRatio ?: return true
        return ReaderAdaptivePolicy.shouldPairPageShapes(
            anchorAspect = a,
            partnerAspect = b,
            pairAspectTolerance = pairAspectTolerance,
            viewportWidthPx = pager.state.width,
            viewportHeightPx = pager.state.height,
        )
    }

    /**
     * Get the anchor page for a spread.
     * RTL: anchor is RIGHT, for LEFT page returns previous RIGHT
     * LTR: anchor is LEFT, for RIGHT page returns previous LEFT
     */
    private fun getSpreadAnchor(page: ViewerPage): ViewerPage {
        if (!isDualPageMode()) return page
        if (page !is ViewerReaderPage) return page

        if (page.spreadPosition == partnerPosition) {
            val prev = page.prev as? ViewerReaderPage ?: return page
            if (prev.page.chapter == page.page.chapter && prev.spreadPosition == anchorPosition &&
                canPairShapes(prev, page)
            ) {
                return prev
            }
        }

        return page
    }

    /** Who [page] pairs with, or null. One verdict for [buildSpreadPage] and [progressPage]. */
    private fun spreadPartner(page: ViewerReaderPage): ViewerReaderPage? {
        if (!isDualPageMode()) return null
        if (page.spreadPosition != anchorPosition) return null
        val next = (page.next as? ViewerReaderPage)?.takeIf { it.page.chapter == page.page.chapter } ?: return null
        return next.takeIf { it.spreadPosition == partnerPosition && canPairShapes(page, it) }
    }

    /** Page to report progress for - the spread's lastmost page, not the anchor. */
    private fun progressPage(page: ViewerPage): ViewerReaderPage? {
        val readerPage = page as? ViewerReaderPage ?: return null
        return spreadPartner(readerPage) ?: readerPage
    }

    private fun buildSpreadPage(page: ViewerPage): ImagePage {
        if (page !is ViewerReaderPage) {
            return page.imagePage
        }

        if (!isDualPageMode()) {
            return page.imagePage
        }

        // Whatever the page is holding takes its half of the seam, decoded or not:
        // [ImagePage.ImageSpread] draws a [ImagePage.Render] side into its own half. A page left
        // out would take the whole viewport instead, hiding its partner with it.
        val imagePage = page.imagePage

        if (page.spreadPosition == SpreadPosition.SINGLE) {
            page.spreadPage = null
            return imagePage
        }

        // Null for a partner reaching here directly, which means no anchor before it - a lone
        // RIGHT at a chapter boundary - so it draws alone on its own side.
        val partnerImagePage = spreadPartner(page)?.imagePage

        // LEFT/RIGHT map directly to the spread's left/right slot - independent of reading
        // direction, which only decides which side is the anchor for pairing purposes above.
        val left = if (page.spreadPosition == SpreadPosition.LEFT) imagePage else partnerImagePage
        val right = if (page.spreadPosition == SpreadPosition.RIGHT) imagePage else partnerImagePage

        // Reuse existing spread if the sides match - preserves transform state
        val existing = page.spreadPage
        if (existing != null && existing.left === left && existing.right === right) {
            return existing
        }

        // Create new spread. Composes the existing page(s) directly, so either side (or both)
        // keeps animating independently via its own already-running frame loop - no copying of
        // animation state needed. The other slot is simply null when there's no partner (yet).
        val spread = ImagePage.ImageSpread(left, right)
        // Fit height and original size apply to a spread too; a new one is built as its sides
        // decode, so this follows their size.
        applyFitModeAnchor(spread)
        page.spreadPage = spread
        return spread
    }

    init {
        // The transition page draws its next-chapter status from a queue snapshot, and
        // this canvas has no recomposition to refresh it — so when the download queue
        // changes (a chapter enqueued from the transition's own button, a download
        // finishing), redraw any transition page on hand so its status line and button
        // catch up, the way the Compose transition's collected state flips it live.
        scope.launch {
            downloadManager.queueState.collect {
                val transitionPages = synchronized(lock) {
                    pageCache.values.filterIsInstance<ViewerTransitionPage>()
                }
                if (transitionPages.isNotEmpty()) {
                    transitionPages.forEach { it.imagePage.invalidate() }
                    pager.state.invalidate()
                }
            }
        }
    }

    init {
        pager.state.apply {
            // Phase 2 of a configuration refresh, at the point the new size actually
            // arrives - see [applyPendingRefit]. Set before any surface exists, and
            // cleared in [destroy] so no stale callback outlives the viewer.
            onResized = { applyPendingRefit() }

            fetchPage = fetch@{ index ->
                val current = currentPage ?: return@fetch null

                // For index 0, return the current spread
                if (index == 0) {
                    return@fetch buildSpreadPage(getSpreadAnchor(current))
                }

                // Navigate by spreads from current
                var page = current
                val step = if (index > 0) 1 else -1
                repeat(abs(index)) {
                    page = nextPage(page, step) ?: return@fetch null
                }

                return@fetch buildSpreadPage(page)
            }

            onTap = { offset ->
                if (!tryDownloadNextChapterTap(offset.x, offset.y)) {
                    when (config.navigator.getAction(PointF(offset.x, offset.y))) {
                        NavigationRegion.MENU -> activity.toggleMenu()
                        NavigationRegion.NEXT -> if (isReversed) moveToPrevious() else moveToNext()
                        NavigationRegion.PREV -> if (isReversed) moveToNext() else moveToPrevious()
                        NavigationRegion.RIGHT -> moveRight()
                        NavigationRegion.LEFT -> moveLeft()
                        NavigationRegion.NONE -> {}
                    }
                }
            }

            onLongTap = { offset ->
                fun pageMenu() {
                    if (activity.viewModel.state.value.menuVisible || config.longTapEnabled) {
                        (currentPage as? ViewerReaderPage)?.let { activity.onPageLongTap(it.page) }
                    }
                }
                if (config.bubbleZoomGesture == ReaderPreferences.BubbleZoomGesture.LONG_PRESS) {
                    // A bubble under the finger opens, a panel frames; anything else is the
                    // menu as before.
                    this@WebGpuViewer.scope.launch {
                        if (!pager.state.showBubble(offset) && !pager.state.zoomToPanel(offset)) {
                            notifyBubbleZoomDeclined()
                            pageMenu()
                        }
                    }
                } else {
                    pageMenu()
                }
            }
        }

        fun applyBubbleZoom() {
            pager.state.bubbleZoomEnabled = config.bubbleZoom
            pager.state.bubbleZoomOnDoubleTap =
                config.bubbleZoomGesture == ReaderPreferences.BubbleZoomGesture.DOUBLE_TAP
            pager.state.panelZoomEnabled = config.panelZoom
        }
        applyBubbleZoom()
        config.bubbleZoomChangedListener = ::applyBubbleZoom

        fun applyDoubleTap() {
            pager.state.doubleTapZoomEnabled = config.doubleTapZoom
            pager.state.doubleTapZoomMillis = config.doubleTapAnimDuration
        }
        applyDoubleTap()
        config.doubleTapChangedListener = ::applyDoubleTap

        fun applyPageTurnSound() {
            if (config.pageTurnSound) {
                if (pageTurnSound == null) pageTurnSound = PageTurnSound(activity)
            } else {
                pageTurnSound?.release()
                pageTurnSound = null
            }
        }
        applyPageTurnSound()
        config.pageTurnSoundChangedListener = ::applyPageTurnSound
        // Paged only, and not while the slider scrubs through pages: that is one move, not a
        // flip per step. isContinuous is read here, not above: a subclass's override isn't set
        // yet while this init runs.
        pager.state.onPageTurn = {
            if (!isContinuous && !activity.isScrollingThroughPages) pageTurnSound?.play()
        }

        if (config.janaiPageUpscaling) {
            ensureJaNaiViewerLease()
        }

        config.imagePropertyChangedListener = {
            if (config.janaiPageUpscaling) {
                ensureJaNaiViewerLease()
            } else {
                releaseJaNaiViewerLease()
            }

            // A theme change comes through here.
            cachedBackgroundColor = null
            cachedOnBackgroundColor = null

            val isDual = isDualPageMode()
            pager.state.apply {
                val animation = if (isDual) config.transitionAnimationDual else config.transitionAnimation
                transition = when (if (config.usePageTransitions) animation else TransitionAnimation.NONE) {
                    TransitionAnimation.BASIC -> if (isVertical) TransitionBasic.Vertical else TransitionBasic
                    TransitionAnimation.FLIP -> TransitionCurl
                    TransitionAnimation.FLIP_LEFT -> TransitionFlipLeft
                    TransitionAnimation.FLIP_RIGHT -> TransitionFlipRight
                    TransitionAnimation.STACK_LEFT -> TransitionStackLeft
                    TransitionAnimation.STACK_RIGHT -> TransitionStackRight
                    TransitionAnimation.STACK_UP -> TransitionStackUp
                    TransitionAnimation.STACK_DOWN -> TransitionStackDown
                    TransitionAnimation.SPHERE -> TransitionSphere
                    TransitionAnimation.CUBE_INSIDE -> TransitionCube
                    TransitionAnimation.CUBE_OUTSIDE -> TransitionCubeOuter
                    TransitionAnimation.FADE -> TransitionFade
                    TransitionAnimation.FADE_WHITE -> TransitionFadeWhite
                    TransitionAnimation.NONE -> TransitionNone
                }

                when (if (isDual) config.cutoutModeDual else config.cutoutMode) {
                    ReaderPreferences.CutoutMode.IGNORE -> avoidCutout = false
                    ReaderPreferences.CutoutMode.AVOID -> {
                        avoidCutout = true
                        alwaysAvoidCutout = false
                    }

                    ReaderPreferences.CutoutMode.SHIFT -> {
                        avoidCutout = true
                        alwaysAvoidCutout = true
                    }
                }

                (this as? ImageViewerContinuousState)?.let {
                    backgroundColor = readerBackgroundColor()
                    homeScale = config.continuousMinWidth / 100f
                    scale = homeScale
                    minScale = if (config.zoomOutDisabled) 0f else 0.1f

                    (this@WebGpuViewer as? WebGpuViewerContinuous)?.let {
                        if (this@WebGpuViewer.useGap) {
                            pageGap = config.continuousGap / 100f
                        }
                    }
                }
            }

            synchronized(lock) {
                decodeQueue.clear()
                loadJobs.values.forEach { it.cancel() }
                loadJobs.clear()
                watchJobs.values.forEach { it.cancel() }
                watchJobs.clear()
                pageCache.values.forEach {
                    it.state = PageState.IDLE
                    (it as? ViewerReaderPage)?.spreadPage?.let(::cleanupImage)
                    cleanupImage(it.imagePage)
                }
                pageCache.clear()

                currentPage = (currentPage as? ViewerReaderPage)?.page?.let { getPage(it) }
                    ?: (currentPage as? ViewerTransitionPage)?.let {
                        getPage(it.prevChapter, it.nextChapter)
                    }

                currentPage?.let { preloadPages(it) }
            }

            pager.state.invalidate()
        }

        config.navigationModeChangedListener = {
            val showOnStart = config.navigationOverlayOnStart || config.forceNavigationOverlay
            activity.binding.navigationOverlay.setNavigation(config.navigator, showOnStart)
        }
    }

    /**
     * A long press that Bubble Zoom declined on a Smart-fit-stretched page
     * ([ImagePage.ImageSingle.homeStretchY] past 1) used to be silent: it fell through
     * to the page menu, which does nothing while the menu is hidden and the long-tap
     * menu is off, so the reader got no sign anything was even attempted. Say why, once
     * per viewer session - a reader who keeps long-pressing isn't told on every press.
     * Declines on unstretched pages keep the old silent fall-through.
     */
    private fun notifyBubbleZoomDeclined() {
        val page = pager.state.getPage(0) as? ImagePage.ImageSingle ?: return
        if (!bubbleZoomDeclineNotice.claim(stretched = page.homeStretchY > 1f)) return
        activity.toast(MR.strings.bubble_zoom_unavailable_on_stretched_page)
    }

    private fun ensureJaNaiViewerLease(): JaNaiPageUpscaler.JaNaiViewerToken? {
        if (destroyed) return null
        val token = synchronized(jaNaiLeaseLock) {
            if (destroyed) {
                null
            } else {
                jaNaiViewerLease ?: jaNaiUpscaler.acquireViewer().also { jaNaiViewerLease = it }
            }
        }
        if (destroyed) {
            releaseJaNaiViewerLease()
            return null
        }
        return token
    }

    private fun releaseJaNaiViewerLease() {
        val lease = synchronized(jaNaiLeaseLock) {
            jaNaiViewerLease.also { jaNaiViewerLease = null }
        }
        lease?.close()
    }

    private fun notifyJaNaiMissingWeights() {
        if (!jaNaiMissingWeightsNotice.claim(missingWeights = true)) return
        scope.launch(Dispatchers.Main) {
            if (!destroyed) {
                activity.toast(MR.strings.pref_janai_missing_weights_notice, Toast.LENGTH_LONG)
            }
        }
    }

    private fun resolvePerformanceBudget(): DevicePerformanceBudget {
        return PerformanceProfileResolver.resolve(
            basePreferences.performanceProfile.get(),
            DevicePerformanceProfile.fromContext(activity),
        ).effectiveBudget
    }

    private data class JaNaiSourceMetadata(
        val width: Int,
        val height: Int,
        val isAnimated: Boolean,
        val isHdrOrGainmap: Boolean,
        val isBitmapFactorySupported: Boolean,
        val pageNameTag: String?,
    )

    private fun inspectSourceMetadata(rawBytes: ByteArray): JaNaiSourceMetadata? {
        return try {
            ImageDecoder.open(ByteArrayInputStream(rawBytes)).use { dec ->
                val format = dec.format
                val frameCount = runCatching { dec.pages }.getOrDefault(1)
                val isAnimated = frameCount > 1 || format == ImageDecoder.Format.GIF
                val isHdrOrGainmap = dec.isHdr || dec.hdrKind != ImageDecoder.HdrKind.NONE
                val bitmapSupported = when (format) {
                    ImageDecoder.Format.PNG,
                    ImageDecoder.Format.JPEG,
                    ImageDecoder.Format.WEBP,
                    -> true
                    ImageDecoder.Format.HEIF -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ImageDecoder.Format.AVIF -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ImageDecoder.Format.GIF,
                    ImageDecoder.Format.JXL,
                    ImageDecoder.Format.TIFF,
                    ImageDecoder.Format.JP2,
                    ImageDecoder.Format.UNKNOWN,
                    -> false
                }
                val pageNameTag = runCatching { dec.getTag("PageName") }.getOrNull()
                JaNaiSourceMetadata(
                    width = dec.width,
                    height = dec.height,
                    isAnimated = isAnimated,
                    isHdrOrGainmap = isHdrOrGainmap,
                    isBitmapFactorySupported = bitmapSupported,
                    pageNameTag = pageNameTag,
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun isEligibleJaNaiDimensions(
        width: Int,
        height: Int,
        budget: DevicePerformanceBudget,
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val pixels = width.toLong() * height.toLong()
        if (width >= JaNaiUpscalePolicy.MAX_SOURCE_WIDTH_PX || pixels >= JaNaiUpscalePolicy.MAX_SOURCE_PIXELS) {
            return false
        }
        val outputPixels = pixels * JaNaiUpscalePolicy.SCALE_FACTOR * JaNaiUpscalePolicy.SCALE_FACTOR
        if (budget.tier == DevicePerformanceTier.CONSTRAINED &&
            outputPixels > JaNaiUpscalePolicy.CONSTRAINED_MAX_OUTPUT_PIXELS
        ) {
            return false
        }
        return true
    }

    override fun destroy() {
        // Before the interrupt: taken mid-decode, only the flag stops the worker parking.
        destroyed = true
        configurationRefreshPending = false
        Choreographer.getInstance().removeFrameCallback(configurationRefreshFrameCallback)
        // No Phase 2 after this: drop the record and the resize hook that would run it.
        pager.state.onResized = null
        scope.cancel()
        releaseJaNaiViewerLease()
        pageTurnSound?.release()
        pageTurnSound = null

        // shutdownNow interrupts the worker out of lock.wait().
        decodeExecutor.shutdownNow()
        decodeDispatcher.close()
        streamExecutor.shutdownNow()
        streamDispatcher.close()

        synchronized(lock) {
            decodeQueue.clear()
            // Nothing can still be animating, so the pin has nothing left to protect.
            pinnedFromPage = null
            pageCache.values.forEach {
                it.state = PageState.IDLE
                (it as? ViewerReaderPage)?.spreadPage?.cleanup()
                it.imagePage.cleanup()
            }
            pageCache.clear()
            pendingRefitSingles.clear()
            pendingRefitFromSize = null
            deferredCleanup.forEach { it.cleanup() }
            deferredCleanup.clear()
            loneIndices.clear()
            shiftedChapters.clear()
            measuredTrims.clear()
            chapterTrimLocks.clear()
            chapterPreloadsInFlight.clear()
            lock.notifyAll()
        }
    }

    override fun getView(): View = pager

    /**
     * If the current page is the transition page and the tap (in view fractions) lands on
     * its download button, enqueue the next chapter and stay put — the WebGPU half of the
     * transition's stay-and-download action. Returns true when the tap was consumed, so
     * it doesn't also turn the page or open the menu.
     */
    private fun tryDownloadNextChapterTap(x: Float, y: Float): Boolean {
        val transition = currentPage as? ViewerTransitionPage ?: return false
        val page = transition.imagePage as? TransitionPage ?: return false
        val target = page.downloadTargetAt(x, y) ?: return false
        activity.downloadChapter(target)
        // The tap just changed the queue state: redraw so the status line and the
        // button catch up (the button goes away once the chapter is queued).
        page.invalidate()
        pager.state.invalidate()
        return true
    }

    /**
     * Asks the loader for [page], after whatever it was asked for before; a request replaces
     * the page's last one. Cancelling it drops the download unless it has started.
     */
    private fun requestDownload(page: ViewerReaderPage) {
        val loader = page.page.chapter.pageLoader ?: return
        if (!config.janaiPageUpscaling && page.page.downloadStream == null) {
            page.page.downloadStream = DownloadStream()
        }
        synchronized(lock) {
            loadJobs.remove(pageKey(page))?.cancel()
            // Undispatched for the HTTP loader, which queues before suspending, so requests queue in
            // order. Other loaders may work first, which mustn't happen here under the lock.
            val start = if (loader is HttpPageLoader) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT
            loadJobs[pageKey(page)] = scope.launch(Dispatchers.IO, start = start) {
                loader.loadPage(page.page)
            }
        }
    }

    /** Downloads [page] if needed, then re-queues it for decode once ready. */
    private fun startPageLoad(page: ViewerReaderPage) {
        val loader = page.page.chapter.pageLoader ?: run {
            synchronized(lock) { if (pageInCache(page)) page.state = PageState.IDLE }
            return
        }

        if (page.page.status == Page.State.Ready) {
            synchronized(lock) {
                if (pageInCache(page) && !page.isDecoded && !page.streaming) {
                    page.state = PageState.IDLE
                    queueForDecode(page, prioritize = currentPage?.let { pageKey(it) == pageKey(page) } ?: false)
                } else if (pageInCache(page)) {
                    page.state = PageState.IDLE
                }
            }
            return
        }

        synchronized(lock) {
            if (!pageInCache(page)) return
            page.state = PageState.LOADING
        }

        if (page.page.status == Page.State.Queue) {
            requestDownload(page)
        }

        val watch = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val downloadProgressJob = launch {
                    page.page.progressFlow.collect { value ->
                        // Set under the lookup's lock, or an eviction's cleanup() lands between.
                        synchronized(lock) {
                            if (!pageInCache(page)) return@collect
                            (page.imagePage as? ProgressPage)?.progress = value / 100f
                        }
                    }
                }

                page.page.statusFlow.takeWhile { state ->
                    // Evicted: stop watching, rather than holding the page until the download ends.
                    if (!synchronized(lock) { pageInCache(page) }) return@takeWhile false

                    when (state) {
                        Page.State.Queue, Page.State.LoadPage -> true
                        Page.State.DownloadImage -> {
                            if (!config.janaiPageUpscaling) {
                                page.page.downloadStream?.let { startStreamDecode(page, it) }
                            }
                            true
                        }
                        is Page.State.Error -> {
                            logcat(LogPriority.ERROR) { "Page load error: ${state.error}" }
                            false
                        }

                        Page.State.Ready -> false
                    }
                }.collect {}

                downloadProgressJob.cancel()

                synchronized(lock) {
                    if (pageInCache(page) && page.state == PageState.LOADING) {
                        page.state = PageState.IDLE
                        if (page.page.status == Page.State.Ready && !page.isDecoded && !page.streaming) {
                            queueForDecode(
                                page,
                                prioritize = currentPage?.let { pageKey(it) == pageKey(page) } ?: false,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                // Reset or destroy; whoever cancelled has already put the state right.
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "startPageLoad error" }
                synchronized(lock) { if (pageInCache(page)) page.state = PageState.IDLE }
            } finally {
                val self = coroutineContext[Job]
                synchronized(lock) {
                    if (watchJobs[pageKey(page)] === self) watchJobs.remove(pageKey(page))
                }
            }
        }
        synchronized(lock) {
            watchJobs.remove(pageKey(page))?.cancel()
            watchJobs[pageKey(page)] = watch
        }
        watch.start()
    }

    /**
     * The largest size a decoded page can ever be shown at on this device, as a
     * (maxWidth, maxHeight) cap on [Image]'s stored size - the memory plumbing that
     * keeps the page cache from holding every page at source resolution.
     *
     * The maximum window size across fold states, not the current surface: a fold or
     * unfold never re-decodes (see [onConfigurationChanged]), so a page capped at the
     * smaller state's size would stay softer than the bigger screen after an unfold.
     * Falls back to the current surface where the platform can't report a maximum.
     * Height is uncapped (0) for the continuous viewer: a webtoon strip is fit by
     * width and scrolled through, so its height is not a display size at all.
     */
    private fun displayCap(): Pair<Int, Int> {
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.windowManager.maximumWindowMetrics.bounds
        } else {
            null
        }
        val metrics = activity.resources.displayMetrics
        val width = bounds?.width()?.takeIf { it > 0 }
            ?: metrics.widthPixels.takeIf { it > 0 }
            ?: pager.state.width
        val height = when {
            isContinuous -> 0
            bounds != null && bounds.height() > 0 -> bounds.height()
            metrics.heightPixels > 0 -> metrics.heightPixels
            else -> pager.state.height
        }
        return width to height
    }

    private suspend fun decodeReaderPage(page: ViewerReaderPage) {
        if (page.page.status != Page.State.Ready) {
            startPageLoad(page)
            return
        }

        val stream = try {
            page.page.stream?.invoke()
        } catch (e: CachedPageMissingException) {
            // The cached file vanished after the page was marked Ready. The loader has dropped the stale entry and
            // put the page back in Queue, so this takes the same path as any page that isn't Ready yet: download
            // again, then decode. No error page, no user action.
            logcat(LogPriority.WARN) { "Cached file for ${pageName(page)} was missing; reloading" }
            startPageLoad(page)
            return
        } ?: run {
            synchronized(lock) { if (pageInCache(page)) page.state = PageState.IDLE }
            return
        }

        stream.use { input ->
            synchronized(lock) {
                if (!pageInCache(page) || page.isDecoded || page.streaming) {
                    if (pageInCache(page)) page.state = PageState.IDLE
                    return
                }
            }

            logcat(LogPriority.INFO) { "Decoding ${pageName(page)}" }
            if (!config.janaiPageUpscaling) {
                ImageDecoder.open(input).use { dec -> buildPage(page, dec, streaming = false) { false } }
                return
            }

            val rawBytes = input.readBytes()
            if (destroyed || !synchronized(lock) { pageInCache(page) }) {
                synchronized(lock) { if (pageInCache(page)) page.state = PageState.IDLE }
                return
            }

            val budget = resolvePerformanceBudget()
            val meta = if (rawBytes.isNotEmpty()) inspectSourceMetadata(rawBytes) else null
            val eligibleByMeta = meta != null &&
                !meta.isAnimated &&
                !meta.isHdrOrGainmap &&
                meta.isBitmapFactorySupported &&
                isEligibleJaNaiDimensions(meta.width, meta.height, budget)

            if (!eligibleByMeta) {
                ByteArrayInputStream(rawBytes).use { originalStream ->
                    ImageDecoder.open(originalStream).use { dec ->
                        buildPage(
                            page = page,
                            dec = dec,
                            streaming = false,
                            overridePageName = meta?.pageNameTag,
                        ) { false }
                    }
                }
                return
            }

            val viewerToken = ensureJaNaiViewerLease()
            val pageIdentity = buildJaNaiPageIdentity(activity.viewModel.manga, page.page)
            val isCancelled = {
                destroyed ||
                    !config.janaiPageUpscaling ||
                    Thread.currentThread().isInterrupted ||
                    synchronized(lock) { !pageInCache(page) || page.isDecoded || page.streaming }
            }
            val sourceHint = JaNaiSourceMetadataHint(
                width = meta.width,
                height = meta.height,
                isAnimated = meta.isAnimated,
                isHdrOrGainmap = meta.isHdrOrGainmap,
                isBitmapFactorySupported = meta.isBitmapFactorySupported,
            )
            val outcome = jaNaiUpscaler.maybeUpscaleBytes(
                pageIdentity = pageIdentity,
                rawBytes = rawBytes,
                budget = budget,
                sourceHint = sourceHint,
                viewerToken = viewerToken,
                skipSynchronousPngEncode = true,
                isCancelled = isCancelled,
            )

            when (outcome) {
                is JaNaiUpscaleOutcome.Upscaled -> {
                    val directPixels = outcome.rgbaPixels
                    if (directPixels != null && outcome.outputWidth > 0 && outcome.outputHeight > 0) {
                        val rgbaBuffer = JaNaiPageUpscaler.argbToDirectRgbaBuffer(directPixels)
                        buildPageFromRgba(
                            page = page,
                            rgbaPixels = rgbaBuffer,
                            width = outcome.outputWidth,
                            height = outcome.outputHeight,
                            overridePageName = meta.pageNameTag,
                        )
                    } else {
                        ByteArrayInputStream(outcome.bytes).use { upscaledStream ->
                            ImageDecoder.open(upscaledStream).use { dec ->
                                buildPage(
                                    page = page,
                                    dec = dec,
                                    streaming = false,
                                    overridePageName = meta.pageNameTag,
                                ) { false }
                            }
                        }
                    }
                }

                is JaNaiUpscaleOutcome.MissingWeights -> {
                    notifyJaNaiMissingWeights()
                    ByteArrayInputStream(rawBytes).use { originalStream ->
                        ImageDecoder.open(originalStream).use { dec ->
                            buildPage(
                                page = page,
                                dec = dec,
                                streaming = false,
                                overridePageName = meta.pageNameTag,
                            ) { false }
                        }
                    }
                }

                JaNaiUpscaleOutcome.Cancelled -> {
                    // Cancellation (e.g. a memory trim terminating the run) must not
                    // strand a still-needed page on its placeholder: decode the
                    // original bytes. Only pages that are gone, decoded, or no
                    // longer wanted take the discard path below.
                    val stillNeeded = !destroyed &&
                        !Thread.currentThread().isInterrupted &&
                        synchronized(lock) {
                            pageInCache(page) && !page.isDecoded && !page.streaming
                        }
                    if (stillNeeded) {
                        ByteArrayInputStream(rawBytes).use { originalStream ->
                            ImageDecoder.open(originalStream).use { dec ->
                                buildPage(
                                    page = page,
                                    dec = dec,
                                    streaming = false,
                                    overridePageName = meta.pageNameTag,
                                ) { false }
                            }
                        }
                    } else {
                        synchronized(lock) {
                            if (pageInCache(page)) page.state = PageState.IDLE
                        }
                    }
                }

                is JaNaiUpscaleOutcome.Skipped,
                is JaNaiUpscaleOutcome.Failed,
                -> {
                    ByteArrayInputStream(rawBytes).use { originalStream ->
                        ImageDecoder.open(originalStream).use { dec ->
                            buildPage(
                                page = page,
                                dec = dec,
                                streaming = false,
                                overridePageName = meta.pageNameTag,
                            ) { false }
                        }
                    }
                }
            }
        }
    }

    private fun pageName(page: ViewerReaderPage): String {
        val p = page.page
        return p.imageUrl?.takeIf { it.isNotEmpty() }
            ?: p.url.takeIf { it.isNotEmpty() }
            ?: "${p.chapter.chapter.name} page ${p.index + 1}"
    }

    /** Decodes [page] while it downloads; on failure the whole-file decode takes over. */
    private fun startStreamDecode(page: ViewerReaderPage, live: DownloadStream) {
        if (config.janaiPageUpscaling) return
        synchronized(lock) {
            if (!pageInCache(page) || page.isDecoded || page.streamedFrom?.get() === live) return
            page.streamedFrom = WeakReference(live)
        }
        scope.launch(streamDispatcher) {
            val claimed = synchronized(lock) {
                val ok = pageInCache(page) && !page.isDecoded && page.page.status == Page.State.DownloadImage
                if (ok) page.streaming = true
                ok
            }
            if (!claimed) return@launch
            try {
                live.reader().use { reader ->
                    // available() 0 stops the read after the header.
                    val headerOnly = object : FilterInputStream(reader) {
                        override fun available() = 0
                    }
                    logcat(LogPriority.INFO) { "Decoding while downloading ${pageName(page)}" }
                    ImageDecoder.open(headerOnly, complete = false).use { dec ->
                        val chunk = ByteArray(STREAM_CHUNK)
                        var fed = false
                        var fedAt = 0L
                        // Blocks for new bytes: decoding again on none only repeats work.
                        buildPage(page, dec, streaming = true) {
                            if (fed) return@buildPage false
                            while (reader.available() == 0 && !reader.ended) {
                                if (!synchronized(lock) { pageInCache(page) }) return@buildPage false
                                reader.await(1, STREAM_WAIT_MS)
                            }
                            val gap = fedAt + STREAM_BATCH_MS - SystemClock.uptimeMillis()
                            if (gap > 0) reader.await(Int.MAX_VALUE, gap)
                            while (reader.available() > 0) dec.pushData(chunk, 0, reader.read(chunk))
                            fedAt = SystemClock.uptimeMillis()
                            if (reader.ended) {
                                dec.markComplete()
                                fed = true
                            }
                            true
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.DEBUG) { "Streaming decode gave up: ${e.message}" }
            } catch (e: OutOfMemoryError) {
                logcat(LogPriority.WARN) { "Streaming decode ran out of memory" }
            } finally {
                synchronized(lock) {
                    page.streaming = false
                    // Failed download: back to the ring for a retry.
                    val preview = page.preview
                    if (pageInCache(page) && page.imagePage === preview && page.page.status is Page.State.Error) {
                        page.preview = null
                        page.imagePage = ProgressPage()
                        cleanupImage(preview)
                        pager.state.invalidate()
                    }
                    if (pageInCache(page) && !page.isDecoded && page.state == PageState.IDLE &&
                        page.page.status == Page.State.Ready
                    ) {
                        queueForDecode(page, prioritize = currentPage?.let { pageKey(it) == pageKey(page) } ?: false)
                    }
                }
            }
        }
    }

    /** Decodes [dec] into [page]. [feed] pushes more bytes, false once all are in. */
    private suspend fun buildPage(
        page: ViewerReaderPage,
        dec: ImageDecoder,
        streaming: Boolean,
        overridePageName: String? = null,
        feed: () -> Boolean,
    ) {
        // The decoder hands the map over unapplied - see ImageDecoder.Gainmap - because how
        // much of it to use depends on the display, so the viewer applies it.
        fun ImageDecoder.Gainmap.toInput() = let {
            GainmapInput(
                pixels = it.pixels,
                width = it.width,
                height = it.height,
                channels = it.channels,
                gamma = it.gamma,
                minContentBoost = it.minContentBoost,
                maxContentBoost = it.maxContentBoost,
                offsetSdr = it.offsetSdr,
                offsetHdr = it.offsetHdr,
            )
        }

        if (isDualPageMode()) {
            val pageName = overridePageName ?: dec.getTag("PageName")
            page.taggedSpreadPosition = when (pageName) {
                "Left" -> SpreadPosition.LEFT
                "Right" -> SpreadPosition.RIGHT
                null -> null
                else -> SpreadPosition.SINGLE
            }
        }

        val backgroundColor = if (config.automaticBackground) null else readerBackgroundColor()

        // SDR only: HDR skips Image's tone mapping; a gain map may need float textures.
        var previewing = streaming && !dec.isHdr && dec.hdrKind != ImageDecoder.HdrKind.GAINMAP

        // Null once the page is unwanted.
        suspend fun nextWhole(onPartial: (suspend (ImageDecoder.Frame) -> Unit)? = null): ImageDecoder.Frame? {
            while (true) {
                if (!synchronized(lock) { pageInCache(page) }) return null
                val f = try {
                    dec.decodeNext()
                } catch (e: ImageDecoder.NeedMoreDataException) {
                    if (!feed()) throw e
                    continue
                }
                if (!f.partial) return f
                // A partial views the decoder's canvas, valid only until the next step.
                f.use { if (onPartial != null && previewing) onPartial(it) }
                feed()
            }
        }

        var preview: ImagePage.ImageSingle? = null

        // Replaces the placeholder, then updates its texture in place.
        suspend fun showPartial(f: ImageDecoder.Frame) {
            if (!previewing || !f.changed) return
            val shown = preview
            if (shown == null) {
                val single = ImagePage.ImageSingle(
                    Image(
                        f.image,
                        f.width,
                        f.height,
                        createMipMaps = false,
                        backgroundColor = backgroundColor ?: readerBackgroundColor(),
                    ),
                ).apply {
                    // The tile cache would go stale.
                    highQuality = false
                }
                val installed = synchronized(lock) {
                    val old = page.imagePage
                    (pageInCache(page) && old is ProgressPage && !old.destroyed).also { ok ->
                        if (!ok) return@also
                        page.preview = single
                        page.imagePage = single
                        cleanupImage(old)
                        if (old.isOnScreen) single.fadeIn()
                        if (!isDualPageMode() && !applyWideZoomIfNeeded(single)) applyFitModeAnchor(single)
                        pager.state.invalidate()
                    }
                }
                if (installed) preview = single else single.cleanup()
                previewing = installed
            } else {
                // Replaced, as by an error page.
                if (synchronized(lock) { page.imagePage !== shown } || shown.destroyed) {
                    previewing = false
                    return
                }
                val rect = Rect(f.dirtyX, f.dirtyY, f.dirtyX + f.dirtyWidth, f.dirtyY + f.dirtyHeight)
                shown.image?.update(f.image, rect)
                shown.invalidate()
                // A spread's page isn't on screen itself.
                pager.state.invalidate()
            }
        }

        // Nothing to preview: the whole-file decode after the download does as well,
        // without holding the one streaming thread through it.
        if (streaming && !previewing) return
        // Brief F Slice 1 (log-only, tag BriefFDiag): codec decode span for the first
        // whole frame. For a streaming decode this also covers the preview uploads
        // showPartial performs on partial frames.
        val briefFDecodeStartMs = SystemClock.uptimeMillis()
        val firstFrame = nextWhole(onPartial = { showPartial(it) }) ?: return
        val briefFDecodeMs = SystemClock.uptimeMillis() - briefFDecodeStartMs
        var secondFrame: ImageDecoder.Frame? = null
        // Whole frames hold native pixels until closed, on every exit.
        try {
            // Streamed, a still's end and gain map are only known once all is in.
            if (streaming) {
                while (feed()) {
                    if (!synchronized(lock) { pageInCache(page) }) return
                }
                if (dec.hasNext) {
                    secondFrame = try {
                        nextWhole() ?: return
                    } catch (e: ImageDecoder.DecodeException) {
                        logcat(LogPriority.DEBUG) { "Treating as a still: ${e.message}" }
                        null
                    }
                }
            }
            val animated = if (streaming) secondFrame != null else dec.hasNext

            // A gain map belongs to a still; its headroom is the map's, not the decoder's.
            val gainmap = if (!animated && dec.hdrKind == ImageDecoder.HdrKind.GAINMAP) {
                dec.getGainmap()
            } else {
                null
            }
            val hdrHeadroom = gainmap?.headroomStops ?: dec.hdrHeadroom

            // Trim is measured per page - in dual mode that is per half, since each half
            // is its own image and buildSpreadPage() composes the two trimmed halves.
            // Animated pages are never trimmed. The black entry is what lets dark pages
            // trim: measurePixels picks the tighter of the two backgrounds, and its
            // edge probe (Trim.detectBackgroundCpu) names the background colour when
            // neither wins.
            val trimMode = effectiveTrimMode()
            val trimColors = if (!animated && trimMode != ReaderPreferences.TrimMode.OFF) {
                listOf(
                    floatArrayOf(1f, 1f, 1f),
                    floatArrayOf(0f, 0f, 0f),
                )
            } else {
                null
            }
            val trimThreshold = trimMode.threshold

            // The display cap for this page's stored size - see [displayCap]. A
            // streaming preview is created at source size (its partial frames land
            // in place by dirty rect) and is brought inside the cap when its whole
            // frame lands - the recap branch where the final image is chosen below.
            val (capWidth, capHeight) = displayCap()

            // The preview's textures become the image, or frame 0; one since replaced or freed
            // (a settings reset) leaves a fresh image to install instead.
            val shown = preview?.takeIf { synchronized(lock) { page.imagePage === it && !it.destroyed } }
            // Only a page the reader hasn't moved re-homes for its trim.
            val wasHome = shown?.atHome == true
            // The size the finished frame will be stored at, preview or not.
            val (cappedFrameWidth, cappedFrameHeight) =
                Image.cappedSize(firstFrame.width, firstFrame.height, capWidth, capHeight)
            val shownImage = shown?.image
            // Brief F Slice 1 (log-only): start of the Image construction span below
            // (CPU preparation + texture upload; Image logs that split under this tag).
            val briefFImageStartMs = SystemClock.uptimeMillis()
            val firstImage = when {
                // No preview to reuse: a fresh image, capped at construction.
                shownImage == null -> Image(
                    firstFrame.image,
                    firstFrame.width,
                    firstFrame.height,
                    createMipMaps = !animated,
                    trimColors = trimColors,
                    trimThreshold = trimThreshold,
                    backgroundColor = backgroundColor,
                    hdr = dec.isHdr,
                    hdrHeadroom = hdrHeadroom,
                    gainmap = gainmap?.toInput(),
                    maxWidth = capWidth,
                    maxHeight = capHeight,
                )
                // The preview already has the size the cap would store: finalise in place.
                shownImage.width == cappedFrameWidth && shownImage.height == cappedFrameHeight ->
                    shownImage.also {
                        it.update(firstFrame.image)
                        if (!animated) it.createMipMaps(firstFrame.image)
                        it.measure(
                            firstFrame.image,
                            trimColors,
                            trimThreshold = trimThreshold,
                            backgroundColor = backgroundColor,
                        )
                    }
                // The preview is bigger than the cap: re-store it at the capped size
                // now that the whole frame is in - see [Image.recap].
                else -> shownImage.also {
                    it.recap(
                        firstFrame.image,
                        cappedFrameWidth,
                        cappedFrameHeight,
                        createMipMaps = !animated,
                        trimColors = trimColors,
                        trimThreshold = trimThreshold,
                        backgroundColor = backgroundColor,
                    )
                }
            }
            // Brief F Slice 1 (log-only): per page, codec decode vs Image construction,
            // and the level-0 size stored vs the decoded source size.
            Log.d(
                "BriefFDiag",
                "page decodeMs=$briefFDecodeMs " +
                    "imageMs=${SystemClock.uptimeMillis() - briefFImageStartMs} " +
                    "src=${firstFrame.width}x${firstFrame.height} " +
                    "level0=${firstImage.width}x${firstImage.height} " +
                    "streaming=$streaming animated=$animated",
            )
            firstFrame.close()

            // The breathing guard: what this page measured is cached as measured, but
            // what it shows is its chapter's locked trim - see [lockedTrimFor]. Applied
            // here, at decode time, so no shown page ever changes trim under the reader.
            if (!animated) {
                synchronized(lock) { firstImage.trim = lockedTrimFor(page, firstImage) }
            }

            // A still is one frame of duration 0.
            val frames = ArrayList<Pair<Image, Int>>(if (animated) dec.pages else 1)
            frames.add(firstImage to if (animated) firstFrame.duration else 0)

            // The preview's image belongs to its page.
            fun discardFrames() {
                val owned = if (shown != null) frames.drop(1) else frames
                if (owned.isNotEmpty()) ImagePage.ImageSingle(owned).cleanup()
            }

            if (animated) {
                var pending = secondFrame
                try {
                    while (pending != null || dec.hasNext) {
                        // Under lock: a decode this long gives an eviction's cleanup() time to land.
                        val stillWanted = synchronized(lock) {
                            pageInCache(page).also { inCache ->
                                if (inCache) {
                                    (page.imagePage as? ProgressPage)?.progress =
                                        (dec.page + 1).toFloat() / dec.pages
                                }
                            }
                        }

                        // Scrolled past: the frames left are work nothing will draw.
                        if (!stillWanted) {
                            discardFrames()
                            return
                        }

                        val frame = pending ?: dec.decodeNext()
                        pending = null
                        val image = frame.use {
                            Image(
                                it.image,
                                it.width,
                                it.height,
                                createMipMaps = false,
                                backgroundColor = firstImage.backgroundColor,
                                hdr = dec.isHdr,
                                hdrHeadroom = hdrHeadroom,
                                maxWidth = capWidth,
                                maxHeight = capHeight,
                            )
                        }
                        frames.add(Pair(image, frame.duration))
                    }
                } catch (e: Throwable) {
                    discardFrames()
                    throw e
                }
            }

            synchronized(lock) {
                if (shown != null) {
                    if (pageInCache(page) && page.imagePage === shown && !shown.destroyed) {
                        // Keeps pan and zoom.
                        page.preview = null
                        shown.highQuality = true
                        if (animated) shown.startAnimationLoop(frames)
                        if (wasHome && firstImage.trim != null) rehome(shown)
                        noteIfLone(page)
                        // Bumps frameVersion, so a transition's cached render of the preview is stale.
                        shown.invalidate()
                        pager.state.invalidate()
                    } else {
                        discardFrames()
                    }
                    if (pageInCache(page)) page.state = PageState.IDLE
                } else if (pageInCache(page) && !page.isDecoded && !page.imagePage.destroyed) {
                    val imagePage = if (animated) ImagePage.ImageSingle(frames) else ImagePage.ImageSingle(firstImage)
                    val oldImagePage = page.imagePage
                    // A failed stream's preview is already showing.
                    val fromPreview = oldImagePage === page.preview
                    page.imagePage = imagePage
                    page.preview = null
                    noteIfLone(page)
                    page.state = PageState.IDLE
                    cleanupImage(oldImagePage)
                    // Fade up from the placeholder's colour, if that placeholder was on screen -
                    // one that decoded out of view has nothing left to fade from.
                    if (oldImagePage.isOnScreen && !fromPreview) imagePage.fadeIn()
                    if (!isDualPageMode()) {
                        if (!applyWideZoomIfNeeded(imagePage)) {
                            applyFitModeAnchor(imagePage)
                        }
                    }
                    pager.state.invalidate()
                } else {
                    if (pageInCache(page)) page.state = PageState.IDLE
                    discardFrames()
                }
            }
        } finally {
            firstFrame.close()
            secondFrame?.close()
        }
    }

    private suspend fun buildPageFromRgba(
        page: ViewerReaderPage,
        rgbaPixels: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        overridePageName: String? = null,
    ) {
        if (isDualPageMode()) {
            page.taggedSpreadPosition = when (overridePageName) {
                "Left" -> SpreadPosition.LEFT
                "Right" -> SpreadPosition.RIGHT
                null -> null
                else -> SpreadPosition.SINGLE
            }
        }

        val backgroundColor = if (config.automaticBackground) null else readerBackgroundColor()
        val trimMode = effectiveTrimMode()
        val trimColors = if (trimMode != ReaderPreferences.TrimMode.OFF) {
            listOf(
                floatArrayOf(1f, 1f, 1f),
                floatArrayOf(0f, 0f, 0f),
            )
        } else {
            null
        }
        val trimThreshold = trimMode.threshold
        val (capWidth, capHeight) = displayCap()
        val firstImage = Image(
            pixels = rgbaPixels,
            width = width,
            height = height,
            createMipMaps = true,
            trimColors = trimColors,
            trimThreshold = trimThreshold,
            backgroundColor = backgroundColor,
            maxWidth = capWidth,
            maxHeight = capHeight,
        )
        synchronized(lock) { firstImage.trim = lockedTrimFor(page, firstImage) }

        synchronized(lock) {
            if (pageInCache(page) && !page.isDecoded && !page.imagePage.destroyed) {
                val imagePage = ImagePage.ImageSingle(firstImage)
                val oldImagePage = page.imagePage
                val fromPreview = oldImagePage === page.preview
                page.imagePage = imagePage
                page.preview = null
                noteIfLone(page)
                page.state = PageState.IDLE
                cleanupImage(oldImagePage)
                if (oldImagePage.isOnScreen && !fromPreview) imagePage.fadeIn()
                if (!isDualPageMode()) {
                    if (!applyWideZoomIfNeeded(imagePage)) {
                        applyFitModeAnchor(imagePage)
                    }
                }
                pager.state.invalidate()
            } else {
                if (pageInCache(page)) page.state = PageState.IDLE
                firstImage.cleanup()
            }
        }
    }

    /** Animates [page] to where a fresh install would place it, e.g. once its trim is known. */
    private fun rehome(page: ImagePage.ImageSingle) {
        val fromX = page.x
        val fromY = page.y
        val fromScale = page.scale
        // Cached from the old size.
        page.homeScale = -1f
        page.homeStretchY = 1f
        page.homeX = 0f
        page.homeY = 0f
        page.minScale = 0f
        // The placement a fresh install gets, read back and undone so it can animate there.
        page.x = page.homeX
        page.y = page.homeY
        page.scale = page.homeScale
        if (!applyWideZoomIfNeeded(page)) applyFitModeAnchor(page)
        val toX = page.x
        val toY = page.y
        val toScale = page.scale
        page.x = fromX
        page.y = fromY
        page.scale = fromScale
        page.animateTo(targetX = toX, targetY = toY, targetScale = toScale)
    }

    private fun applyWideZoomIfNeeded(page: ImagePage.ImageSingle): Boolean {
        if (!config.landscapeZoom) return false

        val screenW = pager.state.width
        val screenH = pager.state.viewportHeight
        if (screenW <= 0 || screenH <= 0) return false

        // don't zoom if it fits at original scale
        if (page.trimWidth <= screenW) return false

        val image = page.image ?: return false

        val aspectRatio = min(
            page.trimWidth.toFloat() / page.trimHeight.toFloat(),
            image.width.toFloat() / image.height.toFloat(),
        )

        // not wide enough
        if (aspectRatio < 1.1) return false

        // Wide page: half the image width is wider than the screen aspect ratio
        if (aspectRatio <= 2f * screenW.toFloat() / screenH) return false

        page.parent = pager.state

        // Half the image width fills the screen width. This fit replaces any Smart-fit
        // stretch wholesale, so the stretch goes with the home scale it belonged to.
        page.homeStretchY = 1f
        page.homeScale = screenW.toFloat() / (page.trimWidth / 2f)

        page.scale = page.homeScale

        val minX = page.minX(page.homeScale)
        val maxX = page.maxX(page.homeScale)

        page.x = when (config.imageZoomType) {
            ZoomStartPosition.LEFT -> maxX
            ZoomStartPosition.RIGHT -> minX
            ZoomStartPosition.CENTER -> 0f
        }

        page.y = page.homeY

        return true
    }

    /**
     * Stretch slice 1: push the live window's adaptive state into [config], resolved from
     * the surface's pixel size. Called at fit time (from [applyStretchAnchor]) rather than
     * cached from onConfigurationChanged - at that callback the surface still reports the
     * OLD size, while a fit always runs against the size actually in force.
     */
    private fun refreshWindowState() {
        val wPx = pager.state.width
        val hPx = pager.state.height
        val size = if (wPx > 0 && hPx > 0) {
            with(pager.state.density) { DpSize(wPx.toDp(), hPx.toDp()) }
        } else {
            val cfg = activity.resources.configuration
            DpSize(cfg.screenWidthDp.dp, cfg.screenHeightDp.dp)
        }
        config.updateWindowState(InkCurlWindowState.resolve(size))
    }

    /**
     * Stretch slice 1: stored scale types 2 (Stretch) and 6 (Smart fit), folded-vertical
     * single pages only. Everywhere else - unfolded, landscape, a spread or spread side,
     * the continuous viewer - these values keep their pre-slice behaviour (the fit-screen
     * sentinel home), so this clears any stale stretch and leaves the home fit alone.
     */
    private fun applyStretchAnchor(page: ImagePage.ImageSingle, scaleType: Int) {
        // The fit below is the only place a stretch is ever set; clearing first means a
        // page refit after unfolding (or a mode switch) can never keep one.
        page.homeStretchY = 1f
        if (isContinuous || page.isHalfWidth) return
        refreshWindowState()
        if (!config.isFoldedVertical) return

        val screenW = pager.state.width
        val screenH = pager.state.viewportHeight
        if (screenW <= 0 || screenH <= 0) return

        val w = page.trimWidth.toFloat()
        val h = page.trimHeight.toFloat()
        if (w <= 0f || h <= 0f) return

        page.parent = pager.state

        when (scaleType) {
            // Stretch: the classic viewer's uniform cover - fills both axes, overflow crops.
            2 -> page.homeScale = SmartFitMath.coverScale(w, h, screenW.toFloat(), screenH)
            // Smart fit: fit-width horizontally, stretched vertically to the fill target.
            else -> {
                page.homeScale = SmartFitMath.fitWidthScale(w, screenW.toFloat())
                page.homeStretchY = SmartFitMath.smartStretchY(
                    w,
                    h,
                    screenW.toFloat(),
                    screenH,
                    config.smartFitFillPercent,
                )
            }
        }
        page.homeScale = page.homeScale.coerceAtLeast(0.01f)

        page.scale = page.homeScale

        val minX = page.minX(page.homeScale)
        val maxX = page.maxX(page.homeScale)

        page.x = when (config.imageZoomType) {
            ZoomStartPosition.LEFT -> maxX
            ZoomStartPosition.RIGHT -> minX
            ZoomStartPosition.CENTER -> 0f
        }

        page.y = page.homeY
    }

    private fun applyFitModeAnchor(page: ImagePage.ImageSingle) {
        val scaleType = config.imageScaleType
        if (scaleType == 2 || scaleType == 6) {
            applyStretchAnchor(page, scaleType)
            return
        }
        if (scaleType != 3 && scaleType != 4 && scaleType != 5) return

        val screenW = pager.state.width
        val screenH = pager.state.viewportHeight
        if (screenW <= 0 || screenH <= 0) return

        val w = page.trimWidth.toFloat()
        val h = page.trimHeight.toFloat()
        if (w <= 0f || h <= 0f) return

        page.parent = pager.state

        page.homeScale = when (scaleType) {
            3 -> screenW / w
            4 -> screenH / h
            else -> 1f // original size
        }.coerceAtLeast(0.01f)

        page.scale = page.homeScale

        if (scaleType == 5) { // original size
            if (page.homeScale < page.minScale) {
                page.minScale = page.homeScale
            }
        }

        val minX = page.minX(page.homeScale)
        val maxX = page.maxX(page.homeScale)

        page.x = when (config.imageZoomType) {
            ZoomStartPosition.LEFT -> maxX
            ZoomStartPosition.RIGHT -> minX
            ZoomStartPosition.CENTER -> 0f
        }

        page.y = page.homeY
    }

    protected fun preloadPage(page: ViewerPage, prioritize: Boolean = false) {
        synchronized(lock) {
            val cachedPage = findInCache(pageKey(page)) ?: return
            if (cachedPage is ViewerReaderPage) {
                queueForDecode(cachedPage, prioritize)
            }
        }
    }

    /**
     * Drops decodes outside [window], and every download not yet started so that [preloadPages]
     * asks again in order. A download already running finishes; its page decodes if it's back
     * in the window by then.
     */
    private fun resetQueues(window: Set<PageKey>) {
        synchronized(lock) {
            val stale = decodeQueue.filter { pageKey(it) !in window }
            decodeQueue.removeAll(stale.toSet())
            stale.forEach { if (it.state == PageState.QUEUED) it.state = PageState.IDLE }

            // All of them: what stays wanted is asked again, in this window's order.
            val iterator = loadJobs.entries.iterator()
            while (iterator.hasNext()) {
                val (key, job) = iterator.next()
                job.cancel()
                iterator.remove()
                if (key in window) continue
                // Never started: its watcher goes too. One downloading keeps it, to decode when done.
                (pageCache[key] as? ViewerReaderPage)?.let {
                    if (it.state == PageState.LOADING && it.page.status == Page.State.Queue) {
                        watchJobs.remove(key)?.cancel()
                        it.state = PageState.IDLE
                    }
                }
            }
        }
    }

    /**
     * Starts [page]'s download now, rather than when the one decode worker reaches it - which a
     * slow decode ahead of it holds up, and which left pages past the loader's own preload
     * waiting. Ready then queues the decode.
     */
    private fun startDownload(page: ViewerPage) {
        synchronized(lock) {
            val cachedPage = findInCache(pageKey(page)) as? ViewerReaderPage ?: return
            if (cachedPage.page.status == Page.State.Ready || cachedPage.isDecoded) return
            when (cachedPage.state) {
                // Watched already: only re-request, in this order.
                PageState.LOADING -> {
                    if (cachedPage.page.status == Page.State.Queue) requestDownload(cachedPage)
                    return
                }
                PageState.DECODING -> return
                // Ready requeues it, once downloaded.
                PageState.QUEUED -> decodeQueue.remove(cachedPage)
                PageState.IDLE -> {}
            }
            cachedPage.state = PageState.IDLE
            startPageLoad(cachedPage)
        }
    }

    protected fun preloadPages(page: ViewerPage) {
        // page may be a stale copy - resolve the live cache entry.
        val key = pageKey(page)
        val cachedPage = synchronized(lock) { findInCache(key) } ?: return

        // prev, then next, then current+partner - the last prioritized call ends up highest.
        val prevPages = mutableListOf<ViewerPage>()
        var p: ViewerPage? = cachedPage
        for (i in 0 until preloadBehind) {
            p = p?.prev ?: break
            prevPages.add(p)
        }
        prevPages.asReversed().forEach { preloadPage(it) }

        val nextPages = mutableListOf<ViewerPage>()
        p = cachedPage
        for (i in 0 until preloadAhead) {
            p = p?.next ?: break
            nextPages.add(p)
        }
        resetQueues((prevPages + cachedPage + nextPages).mapTo(HashSet()) { pageKey(it) })

        // Downloads in reading order, as the loader serves requests of equal priority.
        startDownload(cachedPage)
        nextPages.forEach { startDownload(it) }
        prevPages.forEach { startDownload(it) }

        nextPages.asReversed().forEach { preloadPage(it) }

        cachedPage.next?.let { preloadPage(it, prioritize = true) }
        preloadPage(cachedPage, prioritize = true)
    }

    /**
     * Tells this viewer to set the given [chapters] as active. If the pager is currently idle,
     * it sets the chapters immediately, otherwise they are saved and set when it becomes idle.
     */
    override fun setChapters(chapters: ViewerChapters) {
        // Empty too: lastIndex would be -1, and the requested page is read from it.
        val pages = chapters.currChapter.pages
        if (pages.isNullOrEmpty()) return

        this.viewerChapters = chapters

        // Only when nothing shows yet - re-setting chapters must not move the page.
        val page = currentPage ?: getPage(pages[min(chapters.currChapter.requestedPage, pages.lastIndex)])
        val anchor = getSpreadAnchor(page)
        currentPage = anchor
        progressPage(anchor)?.let { activity.onPageSelected(it.page) }
        preloadPages(anchor)

        pager.state.apply {
            onPageChange = onPageChange@{ delta ->
                // The viewer already showed the page at fetchPage(delta).
                // We need to update currentPage to match that.
                val current = currentPage ?: return@onPageChange

                // Navigate the same way fetchPage does
                var page = current
                val step = if (delta > 0) 1 else -1
                repeat(abs(delta)) {
                    page = nextPage(page, step) ?: return@onPageChange
                }

                // Synchronous, since the viewer walks getPage() from here - stale, and the next
                // scroll step crosses the same boundary again.
                currentPage = page

                // The rest ran here too, on the animation thread under the viewer's scroll lock.
                // Posted in order, so nothing is skipped or reordered - and on this viewer's own
                // MainScope, not the state's: that one dispatches inside the frame callback.
                val settled = page
                this@WebGpuViewer.scope.launch {
                    if (!isContinuous) {
                        if (!activity.isScrollingThroughPages) {
                            activity.hideMenu()
                        }
                        progressPage(settled)?.let { activity.onPageSelected(it.page) }
                    }
                    preloadPages(settled)

                    if (!isContinuous) {
                        (settled as? ViewerTransitionPage)?.let { transitionPage ->
                            if (transitionPage.prevChapter == null || transitionPage.nextChapter == null) {
                                activity.showMenu()
                            }
                        }
                    }
                }
            }

            invalidate()
        }
    }

    /**
     * Tells this viewer to move to the given [page].
     * In dual page mode, aligns to the start of the spread containing the page.
     */
    override fun moveToPage(page: ReaderPage) {
        // Pin first: resolving a target outside the cached window trims the cache.
        pinnedFromPage = currentPage?.let { buildSpreadPage(it) }
        moveToPage(getSpreadAnchor(getPage(page)))
    }

    private fun moveToPage(newPage: ViewerPage) {
        val previousPage = currentPage
        // Before preloadPages below trims the cache - see [pinnedFromPage].
        val fromSpread = previousPage?.let { buildSpreadPage(it) }
        pinnedFromPage = fromSpread
        synchronized(lock) { flushDeferredCleanup() }

        currentPage = newPage
        progressPage(newPage)?.let { activity.onPageSelected(it.page) }
        preloadPages(newPage)

        (newPage as? ViewerTransitionPage)?.let { ViewerTransitionPage ->
            if (ViewerTransitionPage.prevChapter == null || ViewerTransitionPage.nextChapter == null) {
                activity.showMenu()
            }
        }

        if (previousPage == null) return

        val direction = when (previousPage) {
            is ViewerReaderPage if newPage is ViewerReaderPage -> if (previousPage.page.chapter ==
                newPage.page.chapter
            ) {
                (newPage.page.index - previousPage.page.index).coerceIn(-1, 1)
            } else if (previousPage.page.chapter == newPage.prevChapter) {
                1
            } else {
                -1
            }

            is ViewerTransitionPage if newPage is ViewerReaderPage -> if (previousPage.nextChapter ==
                newPage.page.chapter
            ) {
                1
            } else {
                -1
            }

            is ViewerReaderPage if newPage is ViewerTransitionPage -> if (previousPage.page.chapter ==
                newPage.prevChapter
            ) {
                1
            } else {
                -1
            }

            else -> 0
        }

        if (direction != 0 && fromSpread != null) {
            animateTurn(direction, fromSpread)
        } else {
            pager.state.invalidate()
        }
    }

    /** How a [moveToPage] turn is shown. [direction] is 1 forward through the pages, -1 back. */
    protected open fun animateTurn(direction: Int, fromSpread: ImagePage) {
        pager.state.transitionFromPage = fromSpread
        pager.state.animatePageTurn(if (isReversed) direction else -direction)
    }

    fun moveToNext() {
        moveRight()
    }

    fun moveToPrevious() {
        moveLeft()
    }

    protected open fun moveRight() {
        pager.state.getPage(0)?.let { page ->
            if (config.navigateToPan) {
                val minX = page.minX(page.scale)
                val maxX = page.maxX(page.scale)
                // Where a running pan is headed, else where it sits.
                val currentX = page.animationTargetX ?: page.x

                val c = if (isVertical && config.imageZoomType == ZoomStartPosition.RIGHT) -1 else 1
                val x = (currentX - c / page.scale).coerceIn(minX, maxX)

                if (!currentX.closeTo(x)) {
                    page.animateTo(targetX = x, targetY = page.y)
                    return
                }
            }

            navigateSpread(if (isReversed) -1 else 1)
        }
    }

    protected open fun moveLeft() {
        pager.state.getPage(0)?.let { page ->
            if (config.navigateToPan) {
                val minX = page.minX(page.scale)
                val maxX = page.maxX(page.scale)
                val currentX = page.animationTargetX ?: page.x

                val c = if (isVertical && config.imageZoomType == ZoomStartPosition.RIGHT) -1 else 1
                val x = (currentX + c / page.scale).coerceIn(minX, maxX)

                if (!currentX.closeTo(x)) {
                    page.animateTo(targetX = x, targetY = page.y)
                    return
                }
            }

            navigateSpread(if (isReversed) 1 else -1)
        }
    }

    /** Target anchor page one spread past [from], in [direction] (positive = forward). */
    private fun nextPage(from: ViewerPage, direction: Int): ViewerPage? {
        var page = getSpreadAnchor(from)

        page = if (direction > 0) {
            if (page is ViewerReaderPage && spreadPartner(page) != null) {
                page.next?.next ?: return null
            } else {
                page.next ?: return null
            }
        } else {
            page.prev ?: return null
        }

        return getSpreadAnchor(page)
    }

    private fun navigateSpread(direction: Int) {
        val target = currentPage?.let { nextPage(it, direction) } ?: return
        moveToPage(target)
    }

    protected fun moveUp() {
        moveToPrevious()
    }

    protected fun moveDown() {
        moveToNext()
    }

    /**
     * Starts guided reading on the current page, or ends the running session and gives
     * the page back whole. A page that cannot be walked - no InkMap yet, a spread side
     * undecoded - declines with a toast rather than silence behind a menu button. The
     * menu closes behind a session that starts, so the next tap on the page belongs to
     * the session (where a tap ends it), not to menu dismissal.
     */
    fun toggleGuidedReading() {
        if (pager.state.guidedActive) {
            pager.state.endGuidedReading(restore = true)
            return
        }
        scope.launch {
            if (!pager.state.beginGuidedReading()) {
                activity.toast(MR.strings.guided_reading_unavailable)
            }
        }
        if (activity.viewModel.state.value.menuVisible) activity.toggleMenu()
    }

    /**
     * Called from the containing activity when a key [event] is received. It should return true
     * if the event was handled, false otherwise.
     */
    override fun handleKeyEvent(event: KeyEvent): Boolean {
        val isUp = event.action == KeyEvent.ACTION_UP
        val ctrlPressed = event.metaState.and(KeyEvent.META_CTRL_ON) > 0
        // While a guided session runs, the step keys walk it instead of turning pages.
        // The key is consumed either way, so the press that ends a session at its last
        // stop doesn't also turn the page under the reader. Volume keys are untouched:
        // they still turn pages, and a page turn drops the session like a drag does.
        if (pager.state.guidedActive) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (isUp) {
                        val forward = (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != isReversed
                        pager.state.stepGuidedReading(forward)
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (isUp) pager.state.stepGuidedReading(forward = true)
                    return true
                }

                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    if (isUp) pager.state.stepGuidedReading(forward = false)
                    return true
                }
            }
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!config.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!config.volumeKeysInverted.xor(isReversed)) moveDown() else moveUp()
                }
            }

            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (!config.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!config.volumeKeysInverted.xor(isReversed)) moveUp() else moveDown()
                }
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> if (isUp) if (ctrlPressed) moveToNext() else moveRight()
            KeyEvent.KEYCODE_DPAD_LEFT -> if (isUp) if (ctrlPressed) moveToPrevious() else moveLeft()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (isUp) moveDown()
            KeyEvent.KEYCODE_DPAD_UP -> if (isUp) moveUp()
            KeyEvent.KEYCODE_PAGE_DOWN -> if (isUp) moveDown()
            KeyEvent.KEYCODE_PAGE_UP -> if (isUp) moveUp()
            KeyEvent.KEYCODE_MENU -> if (isUp) activity.toggleMenu()
            else -> return false
        }
        return true
    }

    /**
     * Called from the containing activity when a generic motion [event] is received. It should
     * return true if the event was handled, false otherwise.
     */
    override fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_CLASS_POINTER != 0) {
            when (event.action) {
                MotionEvent.ACTION_SCROLL -> {
                    if (event.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0.0f) {
                        moveDown()
                    } else {
                        moveUp()
                    }
                    return true
                }
            }
        }
        return false
    }
}
