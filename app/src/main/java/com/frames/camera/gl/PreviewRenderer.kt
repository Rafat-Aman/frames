package com.frames.camera.gl

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.frames.camera.look.CubeLut
import com.frames.camera.look.FilmParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws the live camera feed through the film pipeline into the cinema frame on screen.
 * Runs on the GLSurfaceView thread; the UI pushes state through the volatile fields.
 */
class PreviewRenderer(private val sources: ShaderSources) : GLSurfaceView.Renderer {

    /** What the UI controls. Replaced as a whole, never mutated. */
    class ViewState(
        val params: FilmParams,
        val lut: CubeLut?,
        val aspect: Float,
        /** Frame rectangle in window pixels (the GL surface covers the whole window). */
        val frameRect: Rect?,
    )

    /** The camera stream, as described by CameraX's SurfaceRequest. */
    class StreamInfo(
        val width: Int,
        val height: Int,
        val hasCameraTransform: Boolean,
        val rotationDegrees: Int,
        val mirroring: Boolean,
    )

    interface Callbacks {
        /** Main thread: a new SurfaceTexture exists and the camera should (re)attach to it. */
        fun onSurfaceTextureReady(texture: SurfaceTexture)
        fun requestRender()
    }

    @Volatile var viewState = ViewState(FilmParams(), null, 2.39f, null)
    @Volatile var streamInfo: StreamInfo? = null
    @Volatile var displayRotationDegrees: Int = 90
    @Volatile var callbacks: Callbacks? = null

    @Volatile var surfaceTexture: SurfaceTexture? = null
        private set

    @Volatile private var lastMapping: FrameMath.Mapping? = null
    @Volatile private var frameAvailable = false

    private var pipeline: FilmPipeline? = null
    private var oesTexture = 0
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private val stMatrix = FloatArray(16)
    private var frameCounter = 0
    private val snapshotRequests = ConcurrentLinkedQueue<(Bitmap) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A fresh EGL context: objects from any previous context are gone.
        pipeline = try {
            FilmPipeline(sources, InputKind.CAMERA_OES)
        } catch (e: Exception) {
            Log.e(TAG, "Pipeline setup failed", e)
            null
        }
        oesTexture = GlUtil.createOesTexture()
        val st = SurfaceTexture(oesTexture)
        st.setOnFrameAvailableListener({
            frameAvailable = true
            callbacks?.requestRender()
        }, mainHandler)
        surfaceTexture = st
        frameAvailable = false
        mainHandler.post { callbacks?.onSurfaceTextureReady(st) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val st = surfaceTexture ?: return
        val pipe = pipeline ?: return
        try {
            st.updateTexImage()
        } catch (e: RuntimeException) {
            return
        }
        st.getTransformMatrix(stMatrix)

        val info = streamInfo
        val vs = viewState
        val rect = vs.frameRect
        if (info == null || rect == null || !frameAvailable || rect.width() <= 0 || rect.height() <= 0) return

        try {
            pipe.setLut(vs.lut)
            // With the camera transform applied the image is upright in the device's natural
            // orientation; what remains is undoing the display rotation.
            val rotation = if (info.hasCameraTransform) FrameMath.normalize(-displayRotationDegrees) else info.rotationDegrees
            val mirror = !info.hasCameraTransform && info.mirroring
            val mapping = FrameMath.forSurfaceTexture(stMatrix, info.width, info.height, rotation, vs.aspect, mirror)
            lastMapping = mapping
            val out = OutputTarget(0, rect.left, surfaceHeight - rect.bottom, rect.width(), rect.height(), flipY = false)
            pipe.render(oesTexture, mapping.glMatrix, rect.width(), rect.height(), out, vs.params, frameCounter++)
            if (snapshotRequests.isNotEmpty()) takeSnapshot(pipe, mapping, vs.aspect)
        } catch (e: Exception) {
            Log.e(TAG, "Preview frame failed", e)
        }
    }

    private fun takeSnapshot(pipe: FilmPipeline, mapping: FrameMath.Mapping, aspect: Float) {
        val w = SNAPSHOT_WIDTH
        val h = max(1, (w / aspect).roundToInt())
        val target = RenderTarget(w, h, halfFloat = false)
        try {
            pipe.render(oesTexture, mapping.glMatrix, w, h, OutputTarget(target.framebuffer, 0, 0, w, h, flipY = true), FilmParams.NEUTRAL, 0)
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buf.rewind()
            full.copyPixelsFromBuffer(buf)
            val small = Bitmap.createScaledBitmap(full, THUMB_WIDTH, max(1, (THUMB_WIDTH / aspect).roundToInt()), true)
            if (small !== full) full.recycle()
            while (true) {
                val cb = snapshotRequests.poll() ?: break
                mainHandler.post { cb(small) }
            }
        } finally {
            target.release()
        }
    }

    /** Asks for a clean (no look, no effects) still of the current frame; delivered on the main thread. */
    fun requestSnapshot(callback: (Bitmap) -> Unit) {
        snapshotRequests.add(callback)
        callbacks?.requestRender()
    }

    /**
     * Maps a point inside the on-screen frame (0..1, y pointing down) to camera buffer pixels,
     * for tap-to-focus. Null until the first frame has been drawn.
     */
    fun frameToBuffer(fx: Float, fyDown: Float): PointF? {
        val m = lastMapping ?: return null
        val info = streamInfo ?: return null
        val uv = m.map(fx.toDouble(), 1.0 - fyDown)
        return PointF((uv[0] * info.width).toFloat(), (uv[1] * info.height).toFloat())
    }

    /** GL thread: free GL objects (the EGL context itself belongs to GLSurfaceView). */
    fun releaseGl() {
        pipeline?.release()
        pipeline = null
        GlUtil.deleteTexture(oesTexture)
        oesTexture = 0
    }

    private companion object {
        const val TAG = "FramesPreview"
        const val SNAPSHOT_WIDTH = 720
        const val THUMB_WIDTH = 240
    }
}
