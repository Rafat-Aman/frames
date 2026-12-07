package com.frames.camera.look

import android.graphics.Bitmap
import java.io.BufferedReader
import java.io.IOException
import kotlin.math.min

/**
 * A 3D colour lookup table in .cube layout: size^3 RGB triplets with red varying
 * fastest, then green, then blue. The input domain is always 0..1; files with
 * other domains (or 1D tables) are resampled into that form when parsed.
 */
class CubeLut(val size: Int, val data: FloatArray, val title: String?) {

    init {
        require(size in 2..MAX_3D_SIZE) { "LUT size $size is out of range" }
        require(data.size == size * size * size * 3) { "LUT has ${data.size} values, expected ${size * size * size * 3}" }
    }

    /** Trilinear lookup of an sRGB colour (components 0..1). Result goes to [out]. */
    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val n1 = size - 1
        val x = r.coerceIn(0f, 1f) * n1
        val y = g.coerceIn(0f, 1f) * n1
        val z = b.coerceIn(0f, 1f) * n1
        val x0 = min(x.toInt(), n1 - 1)
        val y0 = min(y.toInt(), n1 - 1)
        val z0 = min(z.toInt(), n1 - 1)
        val fx = x - x0
        val fy = y - y0
        val fz = z - z0
        val sx = 3
        val sy = size * 3
        val sz = size * size * 3
        val base = z0 * sz + y0 * sy + x0 * sx
        for (c in 0 until 3) {
            val i = base + c
            val c00 = lerp(data[i], data[i + sx], fx)
            val c10 = lerp(data[i + sy], data[i + sy + sx], fx)
            val c01 = lerp(data[i + sz], data[i + sz + sx], fx)
            val c11 = lerp(data[i + sz + sy], data[i + sz + sy + sx], fx)
            out[c] = lerp(lerp(c00, c10, fy), lerp(c01, c11, fy), fz)
        }
    }

    /** CPU version of the look, used for the small thumbnails in the look picker. */
    fun applyTo(src: Bitmap, strength: Float = 1f): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(3)
        for (i in px.indices) {
            val p = px[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            sample(r, g, b, out)
            val rr = to8(r + (out[0] - r) * strength)
            val gg = to8(g + (out[1] - g) * strength)
            val bb = to8(b + (out[2] - b) * strength)
            px[i] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    companion object {
        const val MAX_3D_SIZE = 129
        private const val MAX_1D_SIZE = 65536
        private const val EXPANDED_1D_SIZE = 33

        fun identity(size: Int = 2): CubeLut {
            val data = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                data[i++] = r / (size - 1f)
                data[i++] = g / (size - 1f)
                data[i++] = b / (size - 1f)
            }
            return CubeLut(size, data, "Identity")
        }

        /** Parses Adobe / Resolve style .cube text. Throws [IOException] on anything malformed. */
        fun parse(reader: BufferedReader): CubeLut {
            var title: String? = null
            var size3 = 0
            var size1 = 0
            var domainMin = floatArrayOf(0f, 0f, 0f)
            var domainMax = floatArrayOf(1f, 1f, 1f)
            var values: FloatArray? = null
            var count = 0
            val tokens = FloatArray(3)

            while (true) {
                val raw = reader.readLine() ?: break
                val trimmed = raw.trim()
                if (trimmed.startsWith("TITLE", ignoreCase = true)) {
                    title = trimmed.substring(5).trim().trim('"').ifBlank { null }
                    continue
                }
                val line = trimmed.substringBefore('#').trim()
                if (line.isEmpty()) continue

                if (line[0].isLetter()) {
                    val parts = line.split(WHITESPACE)
                    when (parts[0].uppercase()) {
                        "LUT_3D_SIZE" -> size3 = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad LUT_3D_SIZE")
                        "LUT_1D_SIZE" -> size1 = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad LUT_1D_SIZE")
                        "DOMAIN_MIN" -> domainMin = triple(parts)
                        "DOMAIN_MAX" -> domainMax = triple(parts)
                        "LUT_3D_INPUT_RANGE", "LUT_1D_INPUT_RANGE" -> {
                            val lo = parts.getOrNull(1)?.toFloatOrNull() ?: throw IOException("Bad input range")
                            val hi = parts.getOrNull(2)?.toFloatOrNull() ?: throw IOException("Bad input range")
                            domainMin = floatArrayOf(lo, lo, lo)
                            domainMax = floatArrayOf(hi, hi, hi)
                        }
                        else -> Unit // unknown keywords are allowed by the spec; ignore them
                    }
                    continue
                }

                if (values == null) {
                    val entries = when {
                        size3 > 0 -> {
                            if (size3 !in 2..MAX_3D_SIZE) throw IOException("LUT_3D_SIZE $size3 not supported")
                            size3 * size3 * size3
                        }
                        size1 > 0 -> {
                            if (size1 !in 2..MAX_1D_SIZE) throw IOException("LUT_1D_SIZE $size1 not supported")
                            size1
                        }
                        else -> throw IOException("Missing LUT_3D_SIZE")
                    }
                    values = FloatArray(entries * 3)
                }
                if (count >= values.size) throw IOException("Too many entries")
                parseTriple(line, tokens)
                values[count++] = tokens[0]
                values[count++] = tokens[1]
                values[count++] = tokens[2]
            }

            if (values == null || count != values.size) throw IOException("Incomplete LUT ($count values)")
            for (c in 0 until 3) {
                if (domainMax[c] <= domainMin[c]) throw IOException("Invalid domain")
            }
            return if (size3 > 0) {
                val unitDomain = domainMin.all { it == 0f } && domainMax.all { it == 1f }
                val lut = CubeLut(size3, values, title)
                if (unitDomain) lut else resampleDomain(lut, domainMin, domainMax)
            } else {
                expand1d(values, size1, domainMin, domainMax, title)
            }
        }

        private fun triple(parts: List<String>): FloatArray {
            if (parts.size < 4) throw IOException("Expected three values in ${parts[0]}")
            return FloatArray(3) { parts[it + 1].toFloatOrNull() ?: throw IOException("Bad number in ${parts[0]}") }
        }

        /** Fast whitespace tokenizer for "r g b" data lines. */
        private fun parseTriple(line: String, out: FloatArray) {
            var idx = 0
            var i = 0
            val n = line.length
            while (idx < 3) {
                while (i < n && line[i].isWhitespace()) i++
                if (i >= n) throw IOException("Expected 3 values: '$line'")
                val start = i
                while (i < n && !line[i].isWhitespace()) i++
                out[idx++] = line.substring(start, i).toFloatOrNull() ?: throw IOException("Bad number: '$line'")
            }
        }

        private fun resampleDomain(src: CubeLut, dMin: FloatArray, dMax: FloatArray): CubeLut {
            val n = src.size
            val data = FloatArray(n * n * n * 3)
            val tmp = FloatArray(3)
            var i = 0
            for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
                src.sample(
                    norm(r / (n - 1f), dMin[0], dMax[0]),
                    norm(g / (n - 1f), dMin[1], dMax[1]),
                    norm(b / (n - 1f), dMin[2], dMax[2]),
                    tmp,
                )
                data[i++] = tmp[0]; data[i++] = tmp[1]; data[i++] = tmp[2]
            }
            return CubeLut(n, data, src.title)
        }

        private fun expand1d(table: FloatArray, n: Int, dMin: FloatArray, dMax: FloatArray, title: String?): CubeLut {
            val s = EXPANDED_1D_SIZE
            fun channel(v: Float, c: Int): Float {
                val t = norm(v, dMin[c], dMax[c]) * (n - 1)
                val i0 = min(t.toInt(), n - 2)
                val f = t - i0
                return lerp(table[i0 * 3 + c], table[(i0 + 1) * 3 + c], f)
            }
            val data = FloatArray(s * s * s * 3)
            var i = 0
            for (b in 0 until s) for (g in 0 until s) for (r in 0 until s) {
                data[i++] = channel(r / (s - 1f), 0)
                data[i++] = channel(g / (s - 1f), 1)
                data[i++] = channel(b / (s - 1f), 2)
            }
            return CubeLut(s, data, title)
        }

        private fun norm(v: Float, lo: Float, hi: Float) = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
        private fun to8(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        private val WHITESPACE = Regex("\\s+")
    }
}
