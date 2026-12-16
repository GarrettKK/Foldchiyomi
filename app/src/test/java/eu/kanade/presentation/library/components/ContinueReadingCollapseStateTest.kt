package eu.kanade.presentation.library.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ContinueReadingCollapseStateTest {

    private val collapsePx = 144 // ~48dp at xxhdpi
    private val expandPx = 48 // ~16dp at xxhdpi

    @Test
    fun `stays expanded at top and below collapse threshold`() {
        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = false,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe false

        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = collapsePx - 1,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = false,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe false
    }

    @Test
    fun `collapses at threshold or past first item`() {
        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = collapsePx,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = false,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe true

        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 1,
            firstVisibleItemScrollOffsetPx = 0,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = false,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe true
    }

    @Test
    fun `hysteresis prevents flicker near top and re-expands cleanly below expand threshold`() {
        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = expandPx,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = true,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe true

        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = expandPx - 1,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = true,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe false
    }

    @Test
    fun `hides when empty or selection mode active`() {
        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 2,
            firstVisibleItemScrollOffsetPx = 200,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = true,
            manualOverride = true,
            itemCount = 0,
            selectionMode = false,
        ) shouldBe false

        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 2,
            firstVisibleItemScrollOffsetPx = 200,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = true,
            manualOverride = true,
            itemCount = 3,
            selectionMode = true,
        ) shouldBe false
    }

    @Test
    fun `manual override forces mini boxes or expand until cleared`() {
        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = false,
            manualOverride = true,
            itemCount = 2,
            selectionMode = false,
        ) shouldBe true

        computeContinueReadingCollapsed(
            firstVisibleItemIndex = 3,
            firstVisibleItemScrollOffsetPx = 300,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = true,
            manualOverride = false,
            itemCount = 2,
            selectionMode = false,
        ) shouldBe false
    }

    @Test
    fun `deck alpha fades across the fade range as the deck scrolls away`() {
        val fadeRangePx = 660 // ~220dp at xxhdpi

        continueReadingDeckAlpha(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0,
            fadeRangePx = fadeRangePx,
        ) shouldBe 1f

        continueReadingDeckAlpha(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = fadeRangePx / 2,
            fadeRangePx = fadeRangePx,
        ) shouldBe 0.5f

        continueReadingDeckAlpha(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = fadeRangePx,
            fadeRangePx = fadeRangePx,
        ) shouldBe 0f

        // Past the range the alpha clamps instead of going negative.
        continueReadingDeckAlpha(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = fadeRangePx * 2,
            fadeRangePx = fadeRangePx,
        ) shouldBe 0f

        // Once the deck is no longer the first visible item it is off screen.
        continueReadingDeckAlpha(
            firstVisibleItemIndex = 1,
            firstVisibleItemScrollOffsetPx = 0,
            fadeRangePx = fadeRangePx,
        ) shouldBe 0f
    }

    @Test
    fun `mini strip card width keeps a constant peek on phone widths`() {
        // ~301dp row (cover-screen strip after the Expand pill's slot):
        // the card shrinks below its preferred width so the peek is exact.
        val phoneRow = 301f
        val phoneCard = miniStripCardWidthDp(phoneRow)
        phoneCard shouldBe 211f
        miniStripPeekDp(phoneRow, phoneCard) shouldBe MINI_STRIP_PEEK_DP

        // Wide rows keep the preferred card width and simply show more.
        val wideRow = 600f
        val wideCard = miniStripCardWidthDp(wideRow)
        wideCard shouldBe MINI_STRIP_CARD_PREFERRED_WIDTH_DP
        miniStripPeekDp(wideRow, wideCard) shouldBe
            wideRow - MINI_STRIP_START_PADDING_DP - MINI_STRIP_SPACING_DP -
            MINI_STRIP_CARD_PREFERRED_WIDTH_DP

        // Very narrow rows floor the card width instead of crushing it.
        miniStripCardWidthDp(200f) shouldBe MINI_STRIP_CARD_MIN_WIDTH_DP
    }

    @Test
    fun `deck relative scroll accounts for an item above the deck`() {
        // No item above the deck: values pass through unchanged.
        deckRelativeScroll(0, 0, deckIndex = 0) shouldBe (0 to 0)
        deckRelativeScroll(0, 120, deckIndex = 0) shouldBe (0 to 120)
        deckRelativeScroll(2, 30, deckIndex = 0) shouldBe (2 to 30)

        // Update card above the deck: while the card is the first visible
        // item the deck itself has not scrolled, whatever the card's offset.
        deckRelativeScroll(0, 0, deckIndex = 1) shouldBe (0 to 0)
        deckRelativeScroll(0, 120, deckIndex = 1) shouldBe (0 to 0)

        // Deck first visible: its own offset drives the fade.
        deckRelativeScroll(1, 120, deckIndex = 1) shouldBe (0 to 120)

        // Scrolled past the deck.
        deckRelativeScroll(2, 30, deckIndex = 1) shouldBe (1 to 30)

        // With the card present, the deck stays opaque until it scrolls and
        // can expand again back at the top.
        val (topIndex, topOffset) = deckRelativeScroll(0, 90, deckIndex = 1)
        continueReadingDeckAlpha(topIndex, topOffset, fadeRangePx = 660) shouldBe 1f
        val (deckIndex2, deckOffset) = deckRelativeScroll(1, 0, deckIndex = 1)
        computeContinueReadingCollapsed(
            firstVisibleItemIndex = deckIndex2,
            firstVisibleItemScrollOffsetPx = deckOffset,
            collapseThresholdPx = collapsePx,
            expandThresholdPx = expandPx,
            previouslyCollapsed = true,
            manualOverride = null,
            itemCount = 4,
            selectionMode = false,
        ) shouldBe false
    }

    @Test
    fun `manual collapse override clears only after scrolling away and back to top`() {
        shouldClearManualCollapseOnReturnToTop(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0,
            expandThresholdPx = expandPx,
            wasScrolledAway = false,
        ) shouldBe false

        shouldClearManualCollapseOnReturnToTop(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffsetPx = 0,
            expandThresholdPx = expandPx,
            wasScrolledAway = true,
        ) shouldBe true
    }
}
