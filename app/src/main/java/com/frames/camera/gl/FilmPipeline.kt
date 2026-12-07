package com.frames.camera.gl

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.util.Half
import com.frames.camera.look.CubeLut
import com.frames.camera.look.FilmParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the final pass draws: a framebuffer (0 = screen) and a viewport in it. */
class OutputTarget(
    val framebuffer: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    /** Draw upside down so glReadPixels returns rows top-first. */
    val flipY: Boolean,
)

/**
 * The film look, as a chain of GPU passes (must be created and used on one GL thread):
 *
 *  1. prefilter   source -> small texture A (highlights only)
 *  2. blur A      separable Gaussian, tight (halation)
 *  3. downsample  A -> B (4x smaller)
 *  4. blur B      separable Gaussian, wide (bloom)
 *  5. composite   source + A + B + LUT + grain -> output
 *
 * Texture A has a fixed width regardless of output size, so the glow looks the same
 * in the viewfinder and in the full-resolution photo. Mirrors tools/preview/render_photo.py.
 */
class FilmPipeline(sources: ShaderSources, private val input: InputKind) {

    private val prefilter: GlProgram
    private val blur: GlProgram
    private val downsample: GlProgram
    private val composite: GlProgram
    private val vao: Int
    private val vbo: Int
    private val blackTexture: Int
    private val halfFloat: Boolean = GlUtil.halfFloatRenderable()

    private var lutTexture = 0
    private var lutSize = 2
    private var lut: CubeLut? = null
    private var lutLoaded = false

    private var targets: Array<RenderTarget>? = null
    private var targetsAspect = 0f

    init {
        val vs = sources.vertex()
        prefilter = GlProgram(vs, sources.fragment("prefilter.frag", input))
        blur = GlProgram(vs, sources.fragment("blur.frag", null))
        downsample = GlProgram(vs, sources.fragment("downsample.frag", null))
        composite = GlProgram(vs, sources.fragment("composite.frag", input))

        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        vao = ids[0]
        GLES30.glGenBuffers(1, ids, 0)
        vbo = ids[0]
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buf = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(quad).position(0)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        val black = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        black.put(byteArrayOf(0, 0, 0, -1)).position(0)
        blackTexture = GlUtil.createTexture2D(1, 1, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, black)
        setLut(null)
        GlUtil.checkError("FilmPipeline init")
    }

    /** Uploads the look's 3D LUT (no-op if it is already current). Null = identity. */
    fun setLut(newLut: CubeLut?) {
        if (lutLoaded && newLut === lut) return
        val l = newLut ?: IDENTITY
        if (lutTexture == 0) lutTexture = GlUtil.genTexture()
        // Converted to half floats here and uploaded as an exact RGBA16F/HALF_FLOAT match:
        // letting the driver convert FLOAT -> RGB16F is legal but not reliable everywhere.
        val entries = l.size * l.size * l.size
        val data = ByteBuffer.allocateDirect(entries * 4 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        val one = Half.toHalf(1f)
        for (i in 0 until entries) {
            data.put(Half.toHalf(l.data[i * 3]))
            data.put(Half.toHalf(l.data[i * 3 + 1]))
            data.put(Half.toHalf(l.data[i * 3 + 2]))
            data.put(one)
        }
        data.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA16F, l.size, l.size, l.size, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, data,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GlUtil.checkError("LUT upload")
        lut = newLut
        lutSize = l.size
        lutLoaded = true
    }

    private fun ensureTargets(aspect: Float): Array<RenderTarget> {
        targets?.let { if (it.isNotEmpty() && targetsAspect == aspect) return it }
        targets?.forEach { it.release() }
        val wa = BLUR_A_WIDTH
        val ha = max(1, (BLUR_A_WIDTH / aspect).roundToInt())
        val wb = max(1, wa / 4)
        val hb = max(1, ceil(ha / 4.0).toInt())
        val t = arrayOf(
            RenderTarget(wa, ha, halfFloat), RenderTarget(wa, ha, halfFloat),
            RenderTarget(wb, hb, halfFloat), RenderTarget(wb, hb, halfFloat),
        )
        targets = t
        targetsAspect = aspect
        return t
    }

    private fun bindInput(texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val target = if (input == InputKind.CAMERA_OES) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D
        GLES30.glBindTexture(target, texture)
    }

    private fun bind2d(unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    }

    private fun drawInto(t: RenderTarget) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.framebuffer)
        GLES30.glViewport(0, 0, t.width, t.height)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun blurPass(src: RenderTarget, dst: RenderTarget, sigma: Float, horizontal: Boolean) {
        blur.use()
        blur.float("uFlipY", 1f)
        bind2d(0, src.texture)
        blur.int("uTex", 0)
        if (horizontal) blur.vec2("uTexel", 1f / src.width, 0f) else blur.vec2("uTexel", 0f, 1f / src.height)
        blur.float("uSigma", sigma)
        drawInto(dst)
    }

    /**
     * Renders one frame.
     * @param texMatrix column-major frame -> source texture transform ([FrameMath.Mapping.glMatrix])
     * @param frameWidth/frameHeight size of the frame being produced, in output pixels
     */
    fun render(
        inputTexture: Int,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        out: OutputTarget,
        p: FilmParams,
        seed: Int,
    ) {
        val aspect = frameWidth.toFloat() / frameHeight
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindVertexArray(vao)

        var texA = blackTexture
        var texB = blackTexture
        if (p.halation > 0.001f || p.bloom > 0.001f) {
            val (a1, a2, b1, b2) = ensureTargets(aspect)
            prefilter.use()
            prefilter.float("uFlipY", 1f)
            bindInput(inputTexture)
            prefilter.int("uInput", 0)
            prefilter.mat3("uTexMatrix", texMatrix)
            prefilter.vec2("uDstTexel", 1f / a1.width, 1f / a1.height)
            prefilter.float("uThreshold", THRESHOLD)
            drawInto(a1)

            blurPass(a1, a2, SIGMA_A, horizontal = true)
            blurPass(a2, a1, SIGMA_A, horizontal = false)

            downsample.use()
            downsample.float("uFlipY", 1f)
            bind2d(0, a1.texture)
            downsample.int("uTex", 0)
            downsample.vec2("uSrcTexel", 1f / a1.width, 1f / a1.height)
            drawInto(b1)

            blurPass(b1, b2, SIGMA_B, horizontal = true)
            blurPass(b2, b1, SIGMA_B, horizontal = false)
            texA = a1.texture
            texB = b1.texture
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, out.framebuffer)
        GLES30.glViewport(out.x, out.y, out.width, out.height)
        val c = composite
        c.use()
        c.float("uFlipY", if (out.flipY) -1f else 1f)
        bindInput(inputTexture)
        c.int("uInput", 0)
        c.mat3("uTexMatrix", texMatrix)
        bind2d(1, texA)
        c.int("uBlurA", 1)
        bind2d(2, texB)
        c.int("uBlurB", 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture)
        c.int("uLut", 3)
        c.float("uLutSize", lutSize.toFloat())
        c.float("uLutStrength", if (lut == null) 0f else p.lookStrength)
        c.vec2("uFrameSize", frameWidth.toFloat(), frameHeight.toFloat())
        c.float("uAspect", aspect)
        c.float("uHalation", p.halation)
        c.vec3("uHalationTint", HALATION_TINT[0], HALATION_TINT[1], HALATION_TINT[2])
        c.float("uBloom", p.bloom)
        c.float("uVignette", p.vignette)
        // The softness taps sit ~1 px apart at full resolution; in the smaller viewfinder they
        // would be sub-pixel (invisible) but still cost four extra source reads per pixel.
        val softPx = frameWidth / SOFTNESS_REFERENCE_WIDTH
        c.float("uSoftness", if (softPx < 0.6f) 0f else p.softness)
        c.vec2("uSoftStep", 1f / SOFTNESS_REFERENCE_WIDTH, aspect / SOFTNESS_REFERENCE_WIDTH)
        c.float("uAberration", p.aberration)
        val cell = p.grainScale * frameWidth / GRAIN_REFERENCE_WIDTH
        c.float("uGrain", p.grain)
        c.float("uGrainCell", max(cell, 1f))
        c.float("uGrainGain", min(cell, 1f))
        c.float("uGrainChroma", GRAIN_CHROMA)
        c.uint("uSeed", seed)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glBindVertexArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun release() {
        targets?.forEach { it.release() }
        targets = null
        prefilter.release(); blur.release(); downsample.release(); composite.release()
        GlUtil.deleteTexture(lutTexture)
        GlUtil.deleteTexture(blackTexture)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
    }

    companion object {
        // Keep in sync with tools/preview/render_photo.py
        const val BLUR_A_WIDTH = 480
        const val SIGMA_A = 2.0f
        const val SIGMA_B = 3.0f
        const val THRESHOLD = 0.70f
        val HALATION_TINT = floatArrayOf(1.0f, 0.30f, 0.10f)
        const val GRAIN_REFERENCE_WIDTH = 2400f
        const val SOFTNESS_REFERENCE_WIDTH = 4000f
        const val GRAIN_CHROMA = 0.3f
        private val IDENTITY = CubeLut.identity(2)
    }
}
