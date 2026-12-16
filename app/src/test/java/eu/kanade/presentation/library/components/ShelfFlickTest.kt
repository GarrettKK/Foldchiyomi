package eu.kanade.presentation.library.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ShelfFlickTest {

    // ~90dp on a dense phone screen: the deck's drag-distance bar.
    private val thresholdPx = 200f

    @Test
    fun `long drag past the distance bar navigates by drag direction`() {
        shelfFlickDelta(offsetPx = -260f, velocityXPx = 0f, itemCount = 16, thresholdPx = thresholdPx) shouldBe 1
        shelfFlickDelta(offsetPx = 260f, velocityXPx = 0f, itemCount = 16, thresholdPx = thresholdPx) shouldBe -1
    }

    @Test
    fun `short fast flick navigates by velocity direction`() {
        shelfFlickDelta(offsetPx = -60f, velocityXPx = -1400f, itemCount = 16, thresholdPx = thresholdPx) shouldBe 1
        shelfFlickDelta(offsetPx = 40f, velocityXPx = 900f, itemCount = 16, thresholdPx = thresholdPx) shouldBe -1
    }

    @Test
    fun `short slow drag settles back`() {
        shelfFlickDelta(offsetPx = -60f, velocityXPx = -300f, itemCount = 16, thresholdPx = thresholdPx) shouldBe 0
        shelfFlickDelta(offsetPx = 0f, velocityXPx = 0f, itemCount = 16, thresholdPx = thresholdPx) shouldBe 0
    }

    @Test
    fun `distance wins over a contrary release velocity`() {
        shelfFlickDelta(offsetPx = -260f, velocityXPx = 1500f, itemCount = 16, thresholdPx = thresholdPx) shouldBe 1
        shelfFlickDelta(offsetPx = 260f, velocityXPx = -1500f, itemCount = 16, thresholdPx = thresholdPx) shouldBe -1
    }

    @Test
    fun `a single book never flicks`() {
        shelfFlickDelta(offsetPx = -400f, velocityXPx = -3000f, itemCount = 1, thresholdPx = thresholdPx) shouldBe 0
        shelfFlickDelta(offsetPx = -400f, velocityXPx = -3000f, itemCount = 0, thresholdPx = thresholdPx) shouldBe 0
    }
}
