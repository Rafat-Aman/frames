package com.frames.camera.gl

import android.graphics.Bitmap
import android.opengl.GLES30
import com.frames.camera.look.CubeLut
import com.frames.camera.look.FilmParams
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Develops captured photos at full resolution with the same pipeline as the viewfinder,
 * on a private GL context and thread.
 */
class Darkroom(private val sources: ShaderSources) {

    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "frames-darkroom") }
        .asCoroutineDispatcher()
    private var egl: EglCore? = null
    private var pipeline: FilmPipeline? = null
    private var maxTexture = 4096

    /**
     * @param photo the camera image as stored (sensor orientation)
     * @param rotationDegrees clockwise rotation that makes [photo] upright
     * @param aspect width / height of the frame to cut out (in upright orientation)
     */
    suspend fun develop(
        photo: Bitmap,
        rotationDegrees: Int,
        aspect: Float,
        params: FilmParams,
        lut: CubeLut?,
        seed: Int,
    ): Bitmap = withContext(dispatcher) {
        val pipe = pipeline ?: run {
            egl = EglCore()
            maxTexture = min(GlUtil.maxTextureSize(), 8192)
            FilmPipeline(sources, InputKind.TEXTURE_2D).also { pipeline = it }
        }

        val src = if (max(photo.width, photo.height) > maxTexture) {
            val s = maxTexture.toFloat() / max(photo.width, photo.height)
            Bitmap.createScaledBitmap(photo, (photo.width * s).roundToInt(), (photo.height * s).roundToInt(), true)
        } else {
            photo
        }

        val texture = GlUtil.uploadBitmap(src)
        var target: RenderTarget? = null
        try {
            val mapping = FrameMath.forBitmap(src.width, src.height, rotationDegrees, aspect)
            val w = mapping.outWidth
            val h = mapping.outHeight
            target = RenderTarget(w, h, halfFloat = false)
            pipe.setLut(lut)
            pipe.render(texture, mapping.glMatrix, w, h, OutputTarget(target.framebuffer, 0, 0, w, h, flipY = true), params, seed)
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            GlUtil.checkError("develop")
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buf.rewind()
            out.copyPixelsFromBuffer(buf)
            out
        } finally {
            target?.release()
            GlUtil.deleteTexture(texture)
            if (src !== photo) src.recycle()
        }
    }
}
