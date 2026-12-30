package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UnfoldedLandscapeTest {

    @Test
    fun `inner screen is dual in landscape only`() {
        assertTrue(isUnfoldedLandscape(widthDp = 832f, heightDp = 750f))
        assertFalse(isUnfoldedLandscape(widthDp = 750f, heightDp = 832f))
    }

    @Test
    fun `cover screen is single either way up`() {
        assertFalse(isUnfoldedLandscape(widthDp = 411f, heightDp = 960f))
        assertFalse(isUnfoldedLandscape(widthDp = 960f, heightDp = 411f))
    }

    @Test
    fun `height decides at the tablet threshold`() {
        assertTrue(isUnfoldedLandscape(widthDp = 800f, heightDp = 600f))
        assertFalse(isUnfoldedLandscape(widthDp = 800f, heightDp = 599.9f))
    }

    @Test
    fun `split screen halves of the inner screen are single`() {
        assertFalse(isUnfoldedLandscape(widthDp = 416f, heightDp = 750f))
        assertFalse(isUnfoldedLandscape(widthDp = 832f, heightDp = 375f))
    }

    @Test
    fun `square and empty viewports are single`() {
        assertFalse(isUnfoldedLandscape(widthDp = 750f, heightDp = 750f))
        assertFalse(isUnfoldedLandscape(widthDp = 0f, heightDp = 0f))
    }
}
