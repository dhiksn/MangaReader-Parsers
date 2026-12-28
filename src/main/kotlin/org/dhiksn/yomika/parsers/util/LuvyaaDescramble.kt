package org.dhiksn.yomika.parsers.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Build
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import kotlin.math.floor

/**
 * Descrambler for Luvyaa chapter images (`?sc=v2_<hexSeed>_<cols>x<rows>` or `?sc=v1_<hexSeed>_<stripCount>`).
 *
 * Matches the algorithm in `manga-api/src/utils/luvyaaDescramble.js`.
 */
object LuvyaaDescramble {

    sealed class ScrambleConfig {
        abstract val seed: Int

        data class Grid(
            override val seed: Int,
            val cols: Int,
            val rows: Int,
        ) : ScrambleConfig()

        data class Strip(
            override val seed: Int,
            val count: Int,
        ) : ScrambleConfig()
    }

    /**
     * Parse Luvyaa `sc` query parameter into a [ScrambleConfig].
     * - v2: `v2_<hexSeed>_<cols>x<rows>` (e.g. `v2_5470e4b3_4x5`)
     * - v1: `v1_<hexSeed>_<stripCount>`
     */
    fun parseScrambleParam(sc: String?): ScrambleConfig? {
        if (sc.isNullOrBlank()) return null
        val v2 = Regex("""^v2_([0-9a-fA-F]+)_(\d+)x(\d+)$""").find(sc.trim())
        if (v2 != null) {
            val seed = v2.groupValues[1].toLongOrNull(16)?.toInt() ?: return null
            val cols = v2.groupValues[2].toIntOrNull() ?: return null
            val rows = v2.groupValues[3].toIntOrNull() ?: return null
            return ScrambleConfig.Grid(seed = seed, cols = cols, rows = rows)
        }
        val v1 = Regex("""^v1_([0-9a-fA-F]+)_(\d+)$""").find(sc.trim())
        if (v1 != null) {
            val seed = v1.groupValues[1].toLongOrNull(16)?.toInt() ?: return null
            val count = v1.groupValues[2].toIntOrNull() ?: return null
            return ScrambleConfig.Strip(seed = seed, count = count)
        }
        return null
    }

    /**
     * Extract and parse the `sc` query parameter from an image URL.
     */
    fun extractScrambleFromUrl(url: String?): ScrambleConfig? {
        if (url.isNullOrBlank()) return null
        val match = Regex("""[?&]sc=([^&#]+)""").find(url) ?: return null
        val decoded = runCatching { URLDecoder.decode(match.groupValues[1], "UTF-8") }
            .getOrDefault(match.groupValues[1])
        return parseScrambleParam(decoded)
    }

    /**
     * Build a deterministic permutation matching JS `mulberry32` + Fisher-Yates shuffle.
     */
    internal fun buildPermutation(seed: Int, count: Int): IntArray {
        val n = count.coerceAtLeast(0)
        val arr = IntArray(n) { it }
        if (n < 2) return arr

        var t = seed
        fun nextRandom(): Double {
            t += 1831565813
            var r = (t xor (t ushr 15)) * (1 or t)
            r = (r + (r xor (r ushr 7)) * (61 or r)) xor r
            val u = (r xor (r ushr 14)).toLong() and 0xFFFFFFFFL
            return u.toDouble() / 4294967296.0
        }

        for (i in n - 1 downTo 1) {
            val j = floor(nextRandom() * (i + 1)).toInt()
            val tmp = arr[i]
            arr[i] = arr[j]
            arr[j] = tmp
        }

        if (arr.indices.all { arr[it] == it }) {
            val tmp = arr[0]
            arr[0] = arr[1]
            arr[1] = tmp
        }
        return arr
    }

    private data class StripLayout(val stripHeight: Int, val stripCount: Int)

    private fun calcStripLayout(height: Int, n: Int): StripLayout {
        val h = height.coerceAtLeast(0)
        val g = n.coerceIn(4, 20)
        if (h < 16) return StripLayout(0, 0)
        val stripHeight = ((h / g) / 8) * 8
        if (stripHeight < 8) return StripLayout(0, 0)
        val stripCount = minOf(g, h / stripHeight)
        if (stripCount < 2) return StripLayout(0, 0)
        return StripLayout(stripHeight, stripCount)
    }

    private data class GridLayout(
        val tileWidth: Int,
        val tileHeight: Int,
        val cols: Int,
        val rows: Int,
    )

    private fun calcGridLayout(width: Int, height: Int, c: Int, r: Int): GridLayout {
        val w = width.coerceAtLeast(0)
        val h = height.coerceAtLeast(0)
        val maxCols = c.coerceIn(2, 10)
        val maxRows = r.coerceIn(2, 10)
        if (w < 8 || h < 8) return GridLayout(0, 0, 0, 0)
        val tileWidth = ((w / maxCols) / 8) * 8
        val tileHeight = ((h / maxRows) / 8) * 8
        if (tileWidth < 8 || tileHeight < 8) return GridLayout(0, 0, 0, 0)
        val cols = minOf(maxCols, w / tileWidth)
        val rows = minOf(maxRows, h / tileHeight)
        if (cols * rows < 2) return GridLayout(0, 0, 0, 0)
        return GridLayout(tileWidth, tileHeight, cols, rows)
    }

    /**
     * Descramble an Android [Bitmap]. Returns a new descrambled bitmap (preserving remainder edges),
     * or [src] unchanged if the layout cannot be descrambled.
     */
    fun descrambleBitmap(src: Bitmap, scramble: ScrambleConfig): Bitmap {
        val width = src.width
        val height = src.height

        val copyPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            isFilterBitmap = false
            isDither = false
        }

        when (scramble) {
            is ScrambleConfig.Grid -> {
                val layout = calcGridLayout(width, height, scramble.cols, scramble.rows)
                val total = layout.cols * layout.rows
                if (total < 2) return src

                val perm = buildPermutation(scramble.seed, total)
                val dst = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
                val canvas = Canvas(dst)
                val srcRect = Rect()
                val dstRect = Rect()

                for (i in 0 until total) {
                    val destIdx = perm[i]
                    val sx = (i % layout.cols) * layout.tileWidth
                    val sy = (i / layout.cols) * layout.tileHeight
                    val dx = (destIdx % layout.cols) * layout.tileWidth
                    val dy = (destIdx / layout.cols) * layout.tileHeight
                    srcRect.set(sx, sy, sx + layout.tileWidth, sy + layout.tileHeight)
                    dstRect.set(dx, dy, dx + layout.tileWidth, dy + layout.tileHeight)
                    canvas.drawBitmap(src, srcRect, dstRect, copyPaint)
                }
                return dst
            }

            is ScrambleConfig.Strip -> {
                val layout = calcStripLayout(height, scramble.count)
                if (layout.stripCount < 2) return src

                val perm = buildPermutation(scramble.seed, layout.stripCount)
                val dst = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
                val canvas = Canvas(dst)
                val srcRect = Rect()
                val dstRect = Rect()

                for (i in 0 until layout.stripCount) {
                    val destIdx = perm[i]
                    val sy = i * layout.stripHeight
                    val dy = destIdx * layout.stripHeight
                    srcRect.set(0, sy, width, sy + layout.stripHeight)
                    dstRect.set(0, dy, width, dy + layout.stripHeight)
                    canvas.drawBitmap(src, srcRect, dstRect, copyPaint)
                }
                return dst
            }
        }
    }

    /**
     * Descramble raw image bytes using the given [ScrambleConfig].
     * Returns the re-encoded image bytes (WEBP), or [inputBytes] unchanged if decoding fails
     * or no scrambling applies.
     */
    fun descrambleBytes(
        inputBytes: ByteArray,
        scramble: ScrambleConfig?,
        quality: Int = 88,
    ): ByteArray {
        if (scramble == null || inputBytes.isEmpty()) return inputBytes
        val src = BitmapFactory.decodeByteArray(inputBytes, 0, inputBytes.size) ?: return inputBytes
        val dst = descrambleBitmap(src, scramble)
        if (dst === src) {
            src.recycle()
            return inputBytes
        }

        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        return try {
            val out = ByteArrayOutputStream()
            dst.compress(format, quality, out)
            out.toByteArray()
        } finally {
            dst.recycle()
            src.recycle()
        }
    }

    /**
     * Convenience helper that checks [url] for an `sc` parameter and descrambles [inputBytes]
     * only when present.
     */
    fun descrambleIfNeeded(url: String?, inputBytes: ByteArray, quality: Int = 88): ByteArray {
        val scramble = extractScrambleFromUrl(url) ?: return inputBytes
        return descrambleBytes(inputBytes, scramble, quality)
    }
}
