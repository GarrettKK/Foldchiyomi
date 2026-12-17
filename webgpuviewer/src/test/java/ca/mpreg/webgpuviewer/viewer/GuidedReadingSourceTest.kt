package ca.mpreg.webgpuviewer.viewer

import ca.mpreg.webgpuviewer.viewer.GuidedReadingSource as S
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * Lemmy's standalone GuidedReadingSourceCheck, converted check for check into JUnit
 * tests so the suite runs them - the assertions and fixtures are his, unchanged.
 */
class GuidedReadingSourceTest {

    private val rect = intArrayOf(25, 50, 75, 150)
    private val region = S.region(rect, 100, 200)

    private fun near(actual: FloatArray?, expected: FloatArray): Boolean = actual != null &&
        actual.size == expected.size && actual.indices.all { abs(actual[it] - expected[it]) < 1e-5f }

    @Test
    fun `normalized source bounds`() {
        assertNotNull(region)
        assertEquals(GuidedReadingPlan.Bounds(.25f, .25f, .75f, .75f), region!!.bounds)
    }

    @Test
    fun `stable per-image geometry ID`() {
        assertNotNull(region)
        assertEquals(region!!.id, S.region(rect.copyOf(), 100, 200)?.id)
    }

    @Test
    fun `different panel geometry has distinct ID`() {
        assertNotNull(region)
        assertNotEquals(region!!.id, S.region(intArrayOf(0, 0, 25, 50), 100, 200)?.id)
    }

    @Test
    fun `invalid map dimensions`() {
        assertNull(S.region(rect, 0, 200))
    }

    @Test
    fun `out-of-map or empty rectangle rejected`() {
        assertNull(S.region(intArrayOf(25, 50, 101, 150), 100, 200))
        assertNull(S.region(intArrayOf(25, 50, 25, 150), 100, 200))
    }

    @Test
    fun `padded balloon at image edge survives clipping`() {
        // Detector PAD pushes a seam-touching balloon 4px past the left edge:
        // plain region() drops it, clippedRegion keeps it at the image edge.
        val padded = intArrayOf(-4, 16, 34, 64)
        assertNull(S.region(padded, 100, 200))
        val clipped = S.clippedRegion(padded, 100, 200)
        assertNotNull(clipped)
        assertEquals(GuidedReadingPlan.Bounds(0f, .08f, .34f, .32f), clipped!!.bounds)
    }

    @Test
    fun `padded balloon past far edges clipped to image`() {
        val clipped = S.clippedRegion(intArrayOf(72, 146, 104, 204), 100, 200)
        assertNotNull(clipped)
        assertEquals(GuidedReadingPlan.Bounds(.72f, .73f, 1f, 1f), clipped!!.bounds)
    }

    @Test
    fun `clipped region matches region when fully inside`() {
        assertEquals(region, S.clippedRegion(rect, 100, 200))
    }

    @Test
    fun `rect missing the image entirely clips to nothing`() {
        assertNull(S.clippedRegion(intArrayOf(-20, -20, -8, -8), 100, 200))
        assertNull(S.clippedRegion(intArrayOf(120, 0, 140, 50), 100, 200))
    }

    @Test
    fun `clipped edge balloon still yields its dialogue stop`() {
        val panel = S.region(intArrayOf(0, 0, 100, 200), 100, 200)
        val balloon = S.clippedRegion(intArrayOf(-4, 16, 34, 64), 100, 200)
        assertNotNull(panel)
        assertNotNull(balloon)
        val plan = GuidedReadingPlan.build(
            listOf(panel!!), listOf(balloon!!),
            GuidedReadingPlan.Mode.DIALOGUE, GuidedReadingPlan.Direction.LTR,
        )
        assertEquals(1, plan.stops.size)
        assertEquals(GuidedReadingPlan.Kind.DIALOGUE, plan.stops[0].kind)
        assertEquals(balloon.bounds, plan.stops[0].bounds)
        assertTrue(!plan.needsReview)
    }

    @Test
    fun `portrait letterbox projection`() {
        assertNotNull(region)
        assertTrue(near(S.project(region!!.bounds, floatArrayOf(.1f, 0f, .9f, 1f)), floatArrayOf(.3f, .25f, .7f, .75f)))
    }

    @Test
    fun `spread constituent and anisotropic projection`() {
        assertNotNull(region)
        assertTrue(
            near(
                S.project(region!!.bounds, floatArrayOf(.55f, -.2f, 1.05f, 1.4f)),
                floatArrayOf(.675f, .2f, .925f, 1f),
            ),
        )
    }

    @Test
    fun `invalid viewport placement`() {
        assertNotNull(region)
        assertNull(S.project(region!!.bounds, floatArrayOf(0f, 0f, Float.NaN, 1f)))
        assertNull(S.project(region!!.bounds, floatArrayOf(1f, 0f, 0f, 1f)))
    }

    @Test
    fun `next and previous`() {
        assertEquals(2, S.step(1, 3, true))
        assertEquals(0, S.step(1, 3, false))
    }

    @Test
    fun `clamp ends and reject empty`() {
        assertEquals(0, S.step(0, 3, false))
        assertEquals(2, S.step(2, 3, true))
        assertNull(S.step(0, 0, true))
    }
}
