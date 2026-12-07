package com.frames.camera.look

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Built-in looks live in assets/luts (see tools/lutgen); imported .cube files are
 * copied into the app's private storage so they survive the original being deleted.
 */
class LookRepository(private val context: Context) {

    private val cache = ConcurrentHashMap<String, CubeLut>()
    private val userDir = File(context.filesDir, "luts")

    suspend fun allLooks(): List<Look> = withContext(Dispatchers.IO) { builtIns() + imported() }

    private fun builtIns(): List<Look> {
        val json = context.assets.open("luts/looks.json").bufferedReader().use { it.readText() }
        val arr = JSONObject(json).getJSONArray("looks")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val film = o.optJSONObject("film")
            val base = FilmParams()
            val defaults = if (film == null) base else base.copy(
                grain = film.optDouble("grain", base.grain.toDouble()).toFloat(),
                halation = film.optDouble("halation", base.halation.toDouble()).toFloat(),
                bloom = film.optDouble("bloom", base.bloom.toDouble()).toFloat(),
                vignette = film.optDouble("vignette", base.vignette.toDouble()).toFloat(),
            )
            Look(
                id = o.getString("id"),
                name = o.getString("name"),
                description = o.optString("description"),
                defaults = defaults,
                assetPath = "luts/" + o.getString("file"),
            )
        }
    }

    private fun imported(): List<Look> {
        val files = userDir.listFiles { f -> f.isFile && f.name.endsWith(".cube", ignoreCase = true) } ?: return emptyList()
        return files.sortedBy { it.lastModified() }.map { lookForFile(it) }
    }

    private fun lookForFile(f: File) = Look(
        id = USER_PREFIX + f.name,
        name = f.nameWithoutExtension.replace('_', ' '),
        description = "Imported LUT",
        defaults = FilmParams(),
        file = f,
    )

    /** Parses (and caches) the LUT behind a look. */
    suspend fun lut(look: Look): CubeLut = withContext(Dispatchers.IO) {
        cache[look.id] ?: run {
            val reader = when {
                look.assetPath != null -> context.assets.open(look.assetPath).bufferedReader()
                look.file != null -> look.file.bufferedReader()
                else -> throw IOException("Look ${look.id} has no LUT")
            }
            reader.use { CubeLut.parse(it) }.also { cache[look.id] = it }
        }
    }

    /** Validates and copies a user-picked .cube into app storage. */
    suspend fun import(uri: Uri): Look = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var displayName = "Imported"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { displayName = it.substringBeforeLast('.') }
                if (!c.isNull(1) && c.getLong(1) > MAX_IMPORT_BYTES) throw IOException("File is too large for a LUT")
            }
        }
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_IMPORT_BYTES) throw IOException("File is too large for a LUT")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw IOException("Could not open the file")

        val lut = bytes.inputStream().bufferedReader().use { CubeLut.parse(it) }
        val baseName = (lut.title ?: displayName).ifBlank { displayName }
        userDir.mkdirs()
        val safe = baseName.replace(Regex("[^A-Za-z0-9 _.-]"), "").trim().replace(' ', '_').take(40).ifBlank { "LUT" }
        var target = File(userDir, "$safe.cube")
        var n = 2
        while (target.exists()) {
            target = File(userDir, "${safe}_$n.cube")
            n++
        }
        target.writeBytes(bytes)
        val look = lookForFile(target)
        cache[look.id] = lut
        look
    }

    fun delete(look: Look) {
        look.file?.delete()
        cache.remove(look.id)
    }

    companion object {
        const val USER_PREFIX = "user:"
        private const val MAX_IMPORT_BYTES = 40L * 1024 * 1024
    }
}
