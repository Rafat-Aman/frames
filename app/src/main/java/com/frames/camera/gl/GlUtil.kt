package com.frames.camera.gl

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.Buffer

object GlUtil {

    fun checkError(op: String) {
        val err = GLES30.glGetError()
        if (err != GLES30.GL_NO_ERROR) throw GlException("$op: GL error 0x${Integer.toHexString(err)}")
    }

    fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            val numbered = source.lines().mapIndexed { i, l -> "${i + 1}: $l" }.joinToString("\n")
            throw GlException("Shader compile failed: $log\n$numbered")
        }
        return shader
    }

    fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw GlException("Program link failed: $log")
        }
        return program
    }

    fun genTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        return ids[0]
    }

    fun deleteTexture(id: Int) {
        if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
    }

    fun setLinearClamp(target: Int) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    fun createOesTexture(): Int {
        val id = genTexture()
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        setLinearClamp(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        return id
    }

    fun createTexture2D(width: Int, height: Int, internalFormat: Int, format: Int, type: Int, pixels: Buffer?): Int {
        val id = genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        setLinearClamp(GLES30.GL_TEXTURE_2D)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internalFormat, width, height, 0, format, type, pixels)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return id
    }

    /**
     * Uploads an ARGB_8888 bitmap as a sized RGBA8 texture. (GLUtils.texImage2D's unsized
     * GL_RGBA path turned out not to be sampleable on some GL stacks.)
     */
    fun uploadBitmap(bitmap: Bitmap): Int {
        val src = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val pixels = ByteBuffer.allocateDirect(src.rowBytes * src.height).order(ByteOrder.nativeOrder())
        src.copyPixelsToBuffer(pixels)
        pixels.position(0)
        val id = genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        setLinearClamp(GLES30.GL_TEXTURE_2D)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, src.width, src.height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (src !== bitmap) src.recycle()
        checkError("uploadBitmap")
        return id
    }

    fun maxTextureSize(): Int {
        val v = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, v, 0)
        return v[0]
    }

    /** True when half-float colour buffers are renderable (ES 3.2 core, or via extension). */
    fun halfFloatRenderable(): Boolean {
        val version = GLES30.glGetString(GLES30.GL_VERSION) ?: ""
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        return version.contains("OpenGL ES 3.2") ||
            ext.contains("GL_EXT_color_buffer_half_float") ||
            ext.contains("GL_EXT_color_buffer_float")
    }
}

class GlException(message: String) : RuntimeException(message)

/** A linked program with cached uniform locations. */
class GlProgram(vertexSource: String, fragmentSource: String) {
    val id: Int = GlUtil.linkProgram(vertexSource, fragmentSource)
    private val locations = HashMap<String, Int>()

    fun use() = GLES30.glUseProgram(id)

    private fun loc(name: String): Int = locations.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun int(name: String, v: Int) = loc(name).let { if (it >= 0) GLES30.glUniform1i(it, v) }
    fun uint(name: String, v: Int) = loc(name).let { if (it >= 0) GLES30.glUniform1ui(it, v) }
    fun float(name: String, v: Float) = loc(name).let { if (it >= 0) GLES30.glUniform1f(it, v) }
    fun vec2(name: String, x: Float, y: Float) = loc(name).let { if (it >= 0) GLES30.glUniform2f(it, x, y) }
    fun vec3(name: String, x: Float, y: Float, z: Float) = loc(name).let { if (it >= 0) GLES30.glUniform3f(it, x, y, z) }
    fun mat3(name: String, columnMajor: FloatArray) =
        loc(name).let { if (it >= 0) GLES30.glUniformMatrix3fv(it, 1, false, columnMajor, 0) }

    fun release() = GLES30.glDeleteProgram(id)
}

/** A texture with a framebuffer attached, for intermediate passes or final output. */
class RenderTarget(val width: Int, val height: Int, halfFloat: Boolean) {
    val texture: Int
    val framebuffer: Int

    init {
        var tex = if (halfFloat) {
            GlUtil.createTexture2D(width, height, GLES30.GL_RGBA16F, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        } else {
            GlUtil.createTexture2D(width, height, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        }
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        val fbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        var status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE && halfFloat) {
            // Half float not renderable after all: fall back to 8-bit.
            GlUtil.deleteTexture(tex)
            tex = GlUtil.createTexture2D(width, height, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
            status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GlUtil.deleteTexture(tex)
            GLES30.glDeleteFramebuffers(1, ids, 0)
            throw GlException("Framebuffer ${width}x$height incomplete: 0x${Integer.toHexString(status)}")
        }
        texture = tex
        framebuffer = fbo
    }

    fun release() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
        GlUtil.deleteTexture(texture)
    }
}

/** Minimal EGL setup: an ES 3 context with a 1x1 pbuffer, for off-screen work. */
class EglCore {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: EGLContext
    private val surface: EGLSurface

    init {
        if (display == EGL14.EGL_NO_DISPLAY) throw GlException("No EGL display")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw GlException("eglInitialize failed")
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) || num[0] == 0) {
            throw GlException("No suitable EGL config")
        }
        val config = configs[0]!!
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        if (context == EGL14.EGL_NO_CONTEXT) throw GlException("eglCreateContext failed")
        surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw GlException("eglMakeCurrent failed")
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}
