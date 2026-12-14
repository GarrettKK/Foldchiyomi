package ca.mpreg.webgpuviewer.renderer

import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A downscaled greyscale copy of an image: [luma] is [width] x [height], one byte per pixel, and
 * [scale] maps image pixels onto it. Built with the darkest of each cell's samples rather than
 * their average, so a speech bubble's thin outline survives the shrink unbroken.
 */
class InkMap(val luma: ByteArray, val width: Int, val height: Int, val scale: Float) {

    operator fun get(x: Int, y: Int): Int = luma[y * width + x].toInt() and 0xFF

    companion object {
        /** Longest side of the map - about what a bubble needs to keep its outline and text. */
        private const val MAX_SIDE = 1280

        /** From 8-bit RGBA [pixels], [width] x [height]. */
        fun from(pixels: ByteBuffer, width: Int, height: Int): InkMap? {
            if (width <= 0 || height <= 0) return null
            if (pixels.capacity() < width.toLong() * height * 4) return null
            val scale = min(1f, MAX_SIDE.toFloat() / max(width, height))
            val w = max(1, (width * scale).roundToInt())
            val h = max(1, (height * scale).roundToInt())
            val out = ByteArray(w * h)
            // Each map pixel covers step source pixels; sample a 2x2 spread across it.
            val stepX = width.toFloat() / w
            val stepY = height.toFloat() / h
            val maxX = width - 1
            val maxY = height - 1
            val sx0Arr = IntArray(w) { x -> min(maxX, (x * stepX).toInt()) shl 2 }
            val sx1Arr = IntArray(w) { x -> min(maxX, ((x + 0.5f) * stepX).toInt()) shl 2 }
            val strideBytes = width shl 2

            for (y in 0 until h) {
                val sy0 = min(maxY, (y * stepY).toInt()) * strideBytes
                val sy1 = min(maxY, ((y + 0.5f) * stepY).toInt()) * strideBytes
                val outRow = y * w
                for (x in 0 until w) {
                    val sx0 = sx0Arr[x]
                    val sx1 = sx1Arr[x]
                    var darkest = lumaAtOffset(pixels, sy0 + sx0)
                    val l10 = lumaAtOffset(pixels, sy0 + sx1)
                    if (l10 < darkest) darkest = l10
                    val l01 = lumaAtOffset(pixels, sy1 + sx0)
                    if (l01 < darkest) darkest = l01
                    val l11 = lumaAtOffset(pixels, sy1 + sx1)
                    if (l11 < darkest) darkest = l11
                    out[outRow + x] = darkest.toByte()
                }
            }
            return InkMap(out, w, h, w.toFloat() / width)
        }

        /** Symmetric in red and blue, so RGBA and BGRA read the same. */
        private fun lumaAtOffset(pixels: ByteBuffer, byteOffset: Int): Int {
            val r = pixels.get(byteOffset).toInt() and 0xFF
            val g = pixels.get(byteOffset + 1).toInt() and 0xFF
            val b = pixels.get(byteOffset + 2).toInt() and 0xFF
            return (r + (g shl 1) + b) shr 2
        }
    }
}
