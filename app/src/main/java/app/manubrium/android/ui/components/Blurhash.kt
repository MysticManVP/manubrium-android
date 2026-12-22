package app.manubrium.android.ui.components

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt

/** Turns the short "blurhash" text a server sends with a picture into a tiny blurred copy of it. */
object Blurhash {
    private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~"
    private const val SIZE = 16
    private val seen = LruCache<String, ImageBitmap>(300)

    fun cached(hash: String): ImageBitmap? = seen.get(hash)

    fun image(hash: String): ImageBitmap? = seen.get(hash) ?: pixels(hash, SIZE, SIZE)?.let {
        Bitmap.createBitmap(it, SIZE, SIZE, Bitmap.Config.ARGB_8888).asImageBitmap().also { image -> seen.put(hash, image) }
    }

    /** The picture's average colour, which the text starts with. */
    fun average(hash: String?): Color? {
        if (hash == null || hash.length < 6 || hash.any { it !in DIGITS }) return null
        return Color(0xFF000000.toInt() or hash.substring(2, 6).fold(0) { n, c -> n * 83 + DIGITS.indexOf(c) })
    }

    /** ARGB pixels, or null if the text isn't a blurhash. */
    fun pixels(hash: String, width: Int, height: Int): IntArray? {
        if (hash.length < 6 || hash.any { it !in DIGITS }) return null
        fun number(from: Int, to: Int) = hash.substring(from, to).fold(0) { n, c -> n * 83 + DIGITS.indexOf(c) }
        val size = number(0, 1)
        val nx = size % 9 + 1
        val ny = size / 9 + 1
        if (hash.length != 4 + 2 * nx * ny) return null
        val strength = (number(1, 2) + 1) / 166f
        val colors = Array(nx * ny) { i ->
            if (i == 0) {
                val v = number(2, 6)
                floatArrayOf(linear(v shr 16), linear(v shr 8 and 255), linear(v and 255))
            } else {
                val v = number(4 + i * 2, 6 + i * 2)
                floatArrayOf(part(v / 361, strength), part(v / 19 % 19, strength), part(v % 19, strength))
            }
        }
        return IntArray(width * height) { p ->
            val x = p % width
            val y = p / width
            var r = 0f
            var g = 0f
            var b = 0f
            for (j in 0 until ny) for (i in 0 until nx) {
                val weight = (cos(PI * x * i / width) * cos(PI * y * j / height)).toFloat()
                val c = colors[i + j * nx]
                r += c[0] * weight
                g += c[1] * weight
                b += c[2] * weight
            }
            (255 shl 24) or (srgb(r) shl 16) or (srgb(g) shl 8) or srgb(b)
        }
    }

    private fun part(v: Int, strength: Float): Float {
        val n = (v - 9) / 9f
        return n * abs(n) * strength
    }

    private fun linear(v: Int): Float {
        val n = v / 255f
        return if (n <= 0.04045f) n / 12.92f else ((n + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun srgb(v: Float): Int {
        val n = v.coerceIn(0f, 1f)
        return ((if (n <= 0.0031308f) n * 12.92f else 1.055f * n.pow(1 / 2.4f) - 0.055f) * 255).roundToInt()
    }
}
