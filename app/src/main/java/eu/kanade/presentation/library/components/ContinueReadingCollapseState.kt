package eu.kanade.presentation.library.components

const val CONTINUE_COLLAPSE_THRESHOLD_DP = 48f
const val CONTINUE_EXPAND_HYSTERESIS_DP = 16f

/** Scroll distance over which the expanded deck crossfades out as it scrolls away. */
const val CONTINUE_DECK_FADE_RANGE_DP = 220f

/**
 * Alpha for the expanded Continue Reading deck while the grid scrolls. The deck
 * stays fully opaque at the top, then fades across [fadeRangePx] of scroll so
 * the handoff to the pinned mini strip reads as one crossfade instead of the
 * deck and the strip sitting on screen as two solid states. Once the deck is
 * no longer the first visible item it is off screen anyway, so alpha is 0.
 */
fun continueReadingDeckAlpha(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    fadeRangePx: Int,
): Float {
    if (firstVisibleItemIndex > 0) return 0f
    if (fadeRangePx <= 0) return if (firstVisibleItemScrollOffsetPx > 0) 0f else 1f
    val progress = (firstVisibleItemScrollOffsetPx.toFloat() / fadeRangePx.toFloat()).coerceIn(0f, 1f)
    return 1f - progress
}

/**
 * Re-expresses the grid's first-visible item as a position relative to the
 * Continue Reading deck. Items above the deck (e.g. the app update card)
 * shift the deck's grid index, but until the deck itself is the first
 * visible item it has not scrolled at all, so its relative offset is 0.
 * Feeding deck-relative values to the alpha/collapse calculations keeps
 * them correct whether or not such an item is present.
 */
fun deckRelativeScroll(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    deckIndex: Int,
): Pair<Int, Int> {
    val relativeIndex = (firstVisibleItemIndex - deckIndex).coerceAtLeast(0)
    val relativeOffsetPx = if (firstVisibleItemIndex < deckIndex) {
        0
    } else {
        firstVisibleItemScrollOffsetPx
    }
    return relativeIndex to relativeOffsetPx
}

const val MINI_STRIP_CARD_PREFERRED_WIDTH_DP = 216f
const val MINI_STRIP_CARD_MIN_WIDTH_DP = 150f
const val MINI_STRIP_PEEK_DP = 64f
const val MINI_STRIP_START_PADDING_DP = 16f
const val MINI_STRIP_SPACING_DP = 10f

/**
 * Width of one mini-strip card for a strip row of [rowWidthDp] (the LazyRow's
 * own width, after the Expand pill's slot is taken out of the strip's Row).
 * Cards keep their preferred width on wide rows; on phone-width rows the card
 * shrinks so the NEXT card always peeks by exactly [MINI_STRIP_PEEK_DP]
 * instead of being sliced at whatever remainder the fixed width left over.
 */
fun miniStripCardWidthDp(rowWidthDp: Float): Float {
    val fitting = rowWidthDp - MINI_STRIP_START_PADDING_DP - MINI_STRIP_SPACING_DP - MINI_STRIP_PEEK_DP
    return fitting.coerceIn(MINI_STRIP_CARD_MIN_WIDTH_DP, MINI_STRIP_CARD_PREFERRED_WIDTH_DP)
}

/** How much of the next card shows past the first card, for tests and callers. */
fun miniStripPeekDp(rowWidthDp: Float, cardWidthDp: Float): Float =
    rowWidthDp - MINI_STRIP_START_PADDING_DP - MINI_STRIP_SPACING_DP - cardWidthDp

/**
 * Pure state calculation for Continue Reading scroll-collapse with hysteresis.
 */
fun computeContinueReadingCollapsed(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    collapseThresholdPx: Int,
    expandThresholdPx: Int,
    previouslyCollapsed: Boolean,
    manualOverride: Boolean?,
    itemCount: Int,
    selectionMode: Boolean,
): Boolean {
    if (itemCount <= 0 || selectionMode) return false
    if (manualOverride != null) return manualOverride

    if (!previouslyCollapsed &&
        (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffsetPx >= collapseThresholdPx)
    ) {
        return true
    }

    if (previouslyCollapsed &&
        firstVisibleItemIndex == 0 &&
        firstVisibleItemScrollOffsetPx < expandThresholdPx
    ) {
        return false
    }

    return previouslyCollapsed
}

/**
 * Clears a manual `Mini boxes` collapse only after the user has scrolled away
 * and later scrolled all the way back to the top.
 */
fun shouldClearManualCollapseOnReturnToTop(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    expandThresholdPx: Int,
    wasScrolledAway: Boolean,
): Boolean {
    return wasScrolledAway &&
        firstVisibleItemIndex == 0 &&
        firstVisibleItemScrollOffsetPx < expandThresholdPx
}
