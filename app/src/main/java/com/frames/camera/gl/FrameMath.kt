package com.frames.camera.gl

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Geometry for cutting a cinema frame out of a camera image.
 *
 * Coordinate spaces (all normalised 0..1, y pointing up):
 *  - frame: across the output cinema frame
 *  - W: the source image as it should look upright on screen / in the photo
 *  - P: the source image before rotation (what the texture holds, y up)
 *
 * The resulting matrix maps frame -> texture coordinates and is used by the
 * shaders for every lookup, so all effects are defined in upright frame space.
 * Mirrors frame_matrix() in tools/preview/render_photo.py.
 *
 * Matrices are 3x3 affine, row-major: (x, y) -> (m0 x + m1 y + m2, m3 x + m4 y + m5).
 */
object FrameMath {

    class Mapping(
        /** Row-major frame -> texture transform. */
        val matrix: DoubleArray,
        /** The same transform, column-major for glUniformMatrix3fv. */
        val glMatrix: FloatArray,
        /** Size of the cropped frame in source pixels (the output size of a capture). */
        val outWidth: Int,
        val outHeight: Int,
    ) {
        fun map(fx: Double, fy: Double): DoubleArray = doubleArrayOf(
            matrix[0] * fx + matrix[1] * fy + matrix[2],
            matrix[3] * fx + matrix[4] * fy + matrix[5],
        )
    }

    private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    /** Bitmaps are uploaded top row first, so texture v runs downward. */
    private val FLIP_V = doubleArrayOf(1.0, 0.0, 0.0, 0.0, -1.0, 1.0, 0.0, 0.0, 1.0)
    private val MIRROR_H = doubleArrayOf(-1.0, 0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    fun normalize(degrees: Int): Int = ((degrees % 360) + 360) % 360

    /** Maps W (upright) to P when P must be turned [degrees] clockwise to become upright. */
    fun rotation(degrees: Int): DoubleArray = when (normalize(degrees)) {
        0 -> IDENTITY
        90 -> doubleArrayOf(0.0, -1.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        180 -> doubleArrayOf(-1.0, 0.0, 1.0, 0.0, -1.0, 1.0, 0.0, 0.0, 1.0)
        270 -> doubleArrayOf(0.0, 1.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0, 1.0)
        else -> throw IllegalArgumentException("Rotation must be a multiple of 90, was $degrees")
    }

    fun multiply(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0 until 3) for (j in 0 until 3) {
            r[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
        }
        return r
    }

    private fun toGl(m: DoubleArray) = floatArrayOf(
        m[0].toFloat(), m[3].toFloat(), m[6].toFloat(),
        m[1].toFloat(), m[4].toFloat(), m[7].toFloat(),
        m[2].toFloat(), m[5].toFloat(), m[8].toFloat(),
    )

    /**
     * @param sourceToTexture P -> texture coordinates
     * @param pw/ph P dimensions in pixels
     * @param rotationDegrees clockwise rotation that makes P upright
     * @param aspect frame width / height
     * @param mirror flip horizontally in upright space
     */
    private fun build(
        sourceToTexture: DoubleArray, pw: Int, ph: Int, rotationDegrees: Int, aspect: Float, mirror: Boolean,
    ): Mapping {
        val r = normalize(rotationDegrees)
        val ww = if (r == 90 || r == 270) ph else pw
        val wh = if (r == 90 || r == 270) pw else ph
        val wa = ww.toDouble() / wh
        val fw: Double
        val fh: Double
        val outW: Int
        val outH: Int
        if (aspect >= wa) {
            fw = 1.0; fh = wa / aspect
            outW = ww; outH = (ww / aspect).roundToInt()
        } else {
            fw = aspect / wa; fh = 1.0
            outW = (wh * aspect).roundToInt(); outH = wh
        }
        val crop = doubleArrayOf(fw, 0.0, (1 - fw) / 2, 0.0, fh, (1 - fh) / 2, 0.0, 0.0, 1.0)
        val upright = if (mirror) multiply(MIRROR_H, crop) else crop
        val m = multiply(sourceToTexture, multiply(rotation(r), upright))
        return Mapping(m, toGl(m), outW.coerceAtLeast(1), outH.coerceAtLeast(1))
    }

    /** A decoded photo that needs [rotationDegrees] clockwise to be upright. */
    fun forBitmap(width: Int, height: Int, rotationDegrees: Int, aspect: Float): Mapping =
        build(FLIP_V, width, height, rotationDegrees, aspect, mirror = false)

    /**
     * A camera SurfaceTexture. [st] is SurfaceTexture.getTransformMatrix() (column-major 4x4),
     * which may already contain the sensor rotation; [rotationDegrees] is what is still needed.
     */
    fun forSurfaceTexture(
        st: FloatArray, bufferWidth: Int, bufferHeight: Int, rotationDegrees: Int, aspect: Float, mirror: Boolean,
    ): Mapping {
        val m = doubleArrayOf(
            st[0].toDouble(), st[4].toDouble(), st[12].toDouble(),
            st[1].toDouble(), st[5].toDouble(), st[13].toDouble(),
            0.0, 0.0, 1.0,
        )
        val rotated = abs(st[1]) > abs(st[0])
        val pw = if (rotated) bufferHeight else bufferWidth
        val ph = if (rotated) bufferWidth else bufferHeight
        return build(m, pw, ph, rotationDegrees, aspect, mirror)
    }

    /** Largest rect of the given aspect centred inside (w x h). Returns (left, top, width, height). */
    fun fit(w: Float, h: Float, aspect: Float): FloatArray =
        if (w / h > aspect) {
            val fw = h * aspect
            floatArrayOf((w - fw) / 2f, 0f, fw, h)
        } else {
            val fh = w / aspect
            floatArrayOf(0f, (h - fh) / 2f, w, fh)
        }
}
