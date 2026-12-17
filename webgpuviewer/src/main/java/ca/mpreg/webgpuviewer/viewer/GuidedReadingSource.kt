package ca.mpreg.webgpuviewer.viewer

/** Pure mapping between detector pixels, source-normalized bounds and live viewport placement. */
object GuidedReadingSource {
    fun region(rect: IntArray, width: Int, height: Int): GuidedReadingPlan.Region? {
        if (width <= 0 || height <= 0 || rect.size != 4) return null
        val (l, t, r, b) = rect
        if (l < 0 || t < 0 || r > width || b > height || r <= l || b <= t) return null
        val bounds = GuidedReadingPlan.Bounds(
            l.toFloat() / width, t.toFloat() / height,
            r.toFloat() / width, b.toFloat() / height,
        )
        // IDs are local to the constituent source image, not the viewport, spread or list index.
        return GuidedReadingPlan.Region("${width}x${height}:${l},${t},${r},${b}", bounds, 1f)
    }

    /**
     * Like [region], but clips the rect to the image first. Balloon detections carry
     * detector padding (BubbleDetector PAD) that can extend past the image edge; a
     * successful detection must never be dropped for padding alone. Null only when
     * the rect misses the image entirely or clips down to nothing.
     */
    fun clippedRegion(rect: IntArray, width: Int, height: Int): GuidedReadingPlan.Region? {
        if (width <= 0 || height <= 0 || rect.size != 4) return null
        val (l, t, r, b) = rect
        return region(
            intArrayOf(
                l.coerceIn(0, width), t.coerceIn(0, height),
                r.coerceIn(0, width), b.coerceIn(0, height),
            ),
            width, height,
        )
    }

    fun project(bounds: GuidedReadingPlan.Bounds, placement: FloatArray): FloatArray? {
        if (!bounds.valid || placement.size != 4 || placement.any { !it.isFinite() }) return null
        val (l, t, r, b) = placement
        if (r <= l || b <= t) return null
        return floatArrayOf(
            l + bounds.left * (r - l), t + bounds.top * (b - t),
            l + bounds.right * (r - l), t + bounds.bottom * (b - t),
        )
    }

    fun step(index: Int, count: Int, forward: Boolean): Int? {
        if (index !in 0 until count) return null
        return (index + if (forward) 1 else -1).coerceIn(0, count - 1)
    }
}
