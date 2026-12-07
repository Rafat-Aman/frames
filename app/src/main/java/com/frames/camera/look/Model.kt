package com.frames.camera.look

import org.json.JSONObject
import java.io.File

/** Cinema frame shapes, widest first. */
enum class FrameRatio(val value: Float, val label: String, val title: String) {
    ULTRA_70(2.76f, "2.76", "Ultra 70"),
    SCOPE(2.39f, "2.39", "Scope"),
    UNIVISIUM(2.00f, "2.00", "Univisium"),
    FLAT(1.85f, "1.85", "Flat"),
    HD(16f / 9f, "1.78", "16:9"),
    EUROPEAN(1.66f, "1.66", "European"),
    IMAX(1.43f, "1.43", "IMAX"),
    ACADEMY(1.375f, "1.37", "Academy");

    companion object {
        fun byName(name: String?): FrameRatio = entries.firstOrNull { it.name == name } ?: SCOPE
    }
}

/**
 * The "film stock" part of a look: everything that is not colour.
 * All values are 0..1 slider positions; the shaders map them to physical amounts.
 */
data class FilmParams(
    val lookStrength: Float = 1f,
    val grain: Float = 0.35f,
    val grainSize: Float = 0.5f,
    val halation: Float = 0.35f,
    val bloom: Float = 0.25f,
    val vignette: Float = 0.3f,
    val softness: Float = 0.3f,
    val aberration: Float = 0.25f,
) {
    /** Grain size slider (0..1) to a multiplier of the reference grain size (0.5x .. 1.5x). */
    val grainScale: Float get() = 0.5f + grainSize

    fun toJson(): String = JSONObject().apply {
        put("lookStrength", lookStrength.toDouble())
        put("grain", grain.toDouble())
        put("grainSize", grainSize.toDouble())
        put("halation", halation.toDouble())
        put("bloom", bloom.toDouble())
        put("vignette", vignette.toDouble())
        put("softness", softness.toDouble())
        put("aberration", aberration.toDouble())
    }.toString()

    companion object {
        /** Everything off: used for the clean snapshot that look thumbnails are made from. */
        val NEUTRAL = FilmParams(0f, 0f, 0.5f, 0f, 0f, 0f, 0f, 0f)

        fun fromJson(json: String?, fallback: FilmParams): FilmParams {
            if (json.isNullOrBlank()) return fallback
            return try {
                val o = JSONObject(json)
                fun f(key: String, def: Float) = o.optDouble(key, def.toDouble()).toFloat().coerceIn(0f, 1f)
                FilmParams(
                    lookStrength = f("lookStrength", fallback.lookStrength),
                    grain = f("grain", fallback.grain),
                    grainSize = f("grainSize", fallback.grainSize),
                    halation = f("halation", fallback.halation),
                    bloom = f("bloom", fallback.bloom),
                    vignette = f("vignette", fallback.vignette),
                    softness = f("softness", fallback.softness),
                    aberration = f("aberration", fallback.aberration),
                )
            } catch (e: Exception) {
                fallback
            }
        }
    }
}

/** A colour look (a 3D LUT) plus the film character it ships with. */
data class Look(
    val id: String,
    val name: String,
    val description: String,
    val defaults: FilmParams,
    /** Path inside assets/ for built-in looks. */
    val assetPath: String? = null,
    /** File in app storage for imported .cube files. */
    val file: File? = null,
) {
    val builtIn: Boolean get() = assetPath != null
}
