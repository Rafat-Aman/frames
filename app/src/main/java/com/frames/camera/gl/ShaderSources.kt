package com.frames.camera.gl

import android.content.res.AssetManager

enum class InputKind { CAMERA_OES, TEXTURE_2D }

/**
 * Shader text from assets/shaders, read once. The same files are used by
 * tools/preview/render_photo.py, so desktop previews match the phone.
 */
class ShaderSources(assets: AssetManager) {
    private val files: Map<String, String> = FILES.associateWith { name ->
        assets.open("shaders/$name").bufferedReader().use { it.readText() }
    }

    fun vertex(): String = VERSION + files.getValue("quad.vert")

    /**
     * Assembles a fragment shader. Shaders that read the source image get the right
     * sampler declared here rather than through #ifdef: some GL translators (the Android
     * emulator's, at least) look for the external sampler type in the raw text and then
     * mis-bind an ordinary 2D sampler.
     */
    fun fragment(body: String, input: InputKind?): String = buildString {
        append(VERSION)
        if (input == InputKind.CAMERA_OES) append("#extension GL_OES_EGL_image_external_essl3 : require\n")
        append(files.getValue("common.glsl"))
        when (input) {
            InputKind.CAMERA_OES -> append("uniform mediump samplerExternalOES uInput;\n")
            InputKind.TEXTURE_2D -> append("uniform sampler2D uInput;\n")
            null -> Unit
        }
        if (input != null) append(files.getValue("input.glsl"))
        append(files.getValue(body))
    }

    private companion object {
        const val VERSION = "#version 300 es\n"
        val FILES = listOf(
            "quad.vert", "common.glsl", "input.glsl",
            "prefilter.frag", "blur.frag", "downsample.frag", "composite.frag",
        )
    }
}
