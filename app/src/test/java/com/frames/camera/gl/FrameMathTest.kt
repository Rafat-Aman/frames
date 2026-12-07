package com.frames.camera.gl

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameMathTest {

    private fun assertMaps(m: FrameMath.Mapping, fx: Double, fy: Double, u: Double, v: Double) =
        assertArrayEquals("frame ($fx, $fy)", doubleArrayOf(u, v), m.map(fx, fy), 1e-3)

    @Test
    fun uprightBitmapIsCentreCropped() {
        val m = FrameMath.forBitmap(4000, 3000, 0, 2.39f)
        assertEquals(4000, m.outWidth)
        assertEquals(1674, m.outHeight)
        assertMaps(m, 0.5, 0.5, 0.5, 0.5)
        // frame top-left -> left edge, 22% down from the top of the bitmap (rows run top-down)
        assertMaps(m, 0.0, 1.0, 0.0, 0.221)
        assertMaps(m, 1.0, 0.0, 1.0, 0.779)
    }

    @Test
    fun sensorImageNeedingQuarterTurnBecomesTallFrame() {
        // A 4000x3000 sensor image that must turn 90 deg clockwise: the photo is upright portrait.
        val m = FrameMath.forBitmap(4000, 3000, 90, 2.39f)
        assertEquals(3000, m.outWidth)
        assertEquals(1255, m.outHeight)
        // Upright top-left comes from the stored image's bottom-left region.
        assertMaps(m, 0.0, 1.0, 0.343, 1.0)
        assertMaps(m, 0.5, 0.5, 0.5, 0.5)
    }

    @Test
    fun portraitShotKeepsTheSameSensorArea() {
        // Phone held upright: a tall 1:2.39 frame using the sensor's full long side,
        // i.e. the landscape 4000x1674 frame turned on its side.
        val m = FrameMath.forBitmap(4000, 3000, 90, 1f / 2.39f)
        assertEquals(1674, m.outWidth)
        assertEquals(4000, m.outHeight)
    }

    @Test
    fun cameraSurfaceTextureInLandscape() {
        // Typical back camera: the SurfaceTexture transform carries the 90 deg sensor rotation
        // (u = 1 - t, v = 1 - s). Display is ROTATION_90, so 270 deg remains to be undone.
        val st = FloatArray(16)
        st[0] = 0f; st[1] = -1f; st[4] = -1f; st[5] = 0f; st[10] = 1f; st[12] = 1f; st[13] = 1f; st[15] = 1f
        val m = FrameMath.forSurfaceTexture(st, 1440, 1080, 270, 2.39f, mirror = false)
        assertMaps(m, 0.5, 0.5, 0.5, 0.5)
        // In this orientation the landscape view equals the raw sensor buffer: top-left -> (0, 0.221).
        assertMaps(m, 0.0, 1.0, 0.0, 0.221)
        assertMaps(m, 1.0, 0.0, 1.0, 0.779)
    }

    @Test
    fun fitLetterboxesWideFrames() {
        val r = FrameMath.fit(2000f, 1000f, 2.39f)
        assertEquals(0f, r[0], 1e-3f)
        assertEquals(2000f, r[2], 1e-3f)
        assertEquals(2000f / 2.39f, r[3], 1e-2f)
        val p = FrameMath.fit(2000f, 1000f, 1.375f)
        assertEquals(1000f, p[3], 1e-3f)
        assertEquals((2000f - 1375f) / 2f, p[0], 1e-2f)
    }
}
