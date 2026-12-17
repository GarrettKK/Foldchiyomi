package ca.mpreg.webgpuviewer.viewer

import ca.mpreg.webgpuviewer.viewer.GuidedReadingPlan as G
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Lemmy's standalone GuidedReadingPlanCheck, converted check for check into JUnit
 * tests so the suite runs them - the assertions and fixtures are his, unchanged.
 */
class GuidedReadingPlanTest {

    private fun r(id: String, l: Float, t: Float, rr: Float, b: Float, confidence: Float = 1f) =
        G.Region(id, G.Bounds(l, t, rr, b), confidence)

    private val top = r("top", 0f, 0f, 1f, .45f)
    private val bottom = r("bottom", 0f, .55f, 1f, 1f)
    private val left = r("left", .1f, .1f, .3f, .2f)
    private val right = r("right", .6f, .11f, .8f, .21f)
    private val later = r("later", .2f, .3f, .4f, .4f)
    private val panels = listOf(top, bottom)
    private val balloons = listOf(later, right, left)

    private fun plan(
        p: List<G.Region> = panels,
        b: List<G.Region> = balloons,
        m: G.Mode = G.Mode.DIALOGUE,
        d: G.Direction = G.Direction.LTR,
    ) = G.build(p, b, m, d)

    @Test
    fun `LTR rows and wordless panel`() {
        assertEquals(
            listOf("dialogue:left", "dialogue:right", "dialogue:later", "panel:bottom"),
            plan().stops.map { it.id },
        )
    }

    @Test
    fun `RTL rows`() {
        assertEquals(
            listOf("dialogue:right", "dialogue:left", "dialogue:later", "panel:bottom"),
            plan(d = G.Direction.RTL).stops.map { it.id },
        )
    }

    @Test
    fun `panel mode preserves supplied order`() {
        assertEquals(
            listOf("panel:bottom", "panel:top"),
            plan(p = panels.reversed(), m = G.Mode.PANEL).stops.map { it.id },
        )
    }

    @Test
    fun `no balloons preserves panels`() {
        assertTrue(plan(b = emptyList()).stops.all { it.kind == G.Kind.PANEL })
    }

    @Test
    fun `empty panels falls back`() {
        assertTrue(plan(p = emptyList()).needsReview)
    }

    @Test
    fun `outside panel falls back`() {
        assertEquals(G.Kind.PAGE, plan(b = listOf(r("gap", .1f, .46f, .2f, .54f))).stops.single().kind)
    }

    @Test
    fun `ambiguous ownership falls back`() {
        assertTrue(plan(p = listOf(top, top.copy(id = "overlap")), b = listOf(left)).needsReview)
    }

    @Test
    fun `low confidence falls back`() {
        assertTrue(plan(b = listOf(left.copy(confidence = .1f))).needsReview)
    }

    @Test
    fun `invalid coordinates fall back`() {
        assertTrue(plan(b = listOf(left.copy(bounds = G.Bounds(Float.NaN, 0f, .2f, .2f)))).needsReview)
    }

    @Test
    fun `duplicate region IDs fall back`() {
        assertTrue(plan(b = listOf(left, left)).needsReview)
    }

    @Test
    fun `stable result on detector input permutation`() {
        assertEquals(plan().stops, plan(b = balloons.reversed()).stops)
    }

    @Test
    fun `bubble confidence does not block panel mode`() {
        assertFalse(plan(b = listOf(left.copy(confidence = 0f)), m = G.Mode.PANEL).needsReview)
    }

    @Test
    fun `RTL spread - ambiguous right page falls back, wordless left page keeps panel stops`() {
        // Right constituent, read first in RTL: two half panels and one balloon
        // straddling the seam between them - ownership is ambiguous (equal overlap,
        // no margin), so the whole constituent page becomes the stop, flagged.
        val rightPlan = plan(
            p = listOf(r("r-left", 0f, 0f, .5f, 1f), r("r-right", .5f, 0f, 1f, 1f)),
            b = listOf(r("straddle", .4f, .1f, .6f, .2f)),
            d = G.Direction.RTL,
        )
        assertTrue(rightPlan.needsReview)
        assertEquals(listOf(G.Kind.PAGE), rightPlan.stops.map { it.kind })

        // Left constituent: two valid panels and no balloons at all - the valid
        // empty list keeps one stop per panel, nothing flagged.
        val leftPlan = plan(
            p = listOf(r("l-top", 0f, 0f, 1f, .45f), r("l-bottom", 0f, .55f, 1f, 1f)),
            b = emptyList(),
            d = G.Direction.RTL,
        )
        assertFalse(leftPlan.needsReview)
        assertEquals(listOf("panel:l-top", "panel:l-bottom"), leftPlan.stops.map { it.id })

        // The session flattens a spread's constituents in reading order - RTL:
        // right side first - into one target list, so the fallback stop and the
        // panel stops are consecutive stops with no page turn between them.
        val spreadStops = rightPlan.stops + leftPlan.stops
        assertEquals(listOf("page", "panel:l-top", "panel:l-bottom"), spreadStops.map { it.id })
    }
}
