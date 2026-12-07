package com.frames.camera.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.frames.camera.camera.CapturedPhoto
import com.frames.camera.capture.PhotoSaver
import com.frames.camera.gl.Darkroom
import com.frames.camera.gl.ShaderSources
import com.frames.camera.look.CubeLut
import com.frames.camera.look.FilmParams
import com.frames.camera.look.FrameRatio
import com.frames.camera.look.Look
import com.frames.camera.look.LookRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

enum class Panel { NONE, LOOKS, FRAME, FILM }

data class UiState(
    val looks: List<Look> = emptyList(),
    val look: Look? = null,
    val lut: CubeLut? = null,
    val film: FilmParams = FilmParams(),
    val ratio: FrameRatio = FrameRatio.SCOPE,
    val flashMode: Int = ImageCapture.FLASH_MODE_OFF,
    val lensFacing: Int = CameraSelector.LENS_FACING_BACK,
    val showGrid: Boolean = false,
    val panel: Panel = Panel.NONE,
    val thumbnails: Map<String, ImageBitmap> = emptyMap(),
    val lastPhoto: Uri? = null,
    val lastThumb: ImageBitmap? = null,
    val developing: Int = 0,
    /** One-shot user message; cleared with [CameraViewModel.messageShown]. */
    val message: String? = null,
)

class CameraViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("frames", Context.MODE_PRIVATE)
    private val repo = LookRepository(app)
    val shaders = ShaderSources(app.assets)
    private val darkroom = Darkroom(shaders)
    private var thumbJob: Job? = null

    private val _state = MutableStateFlow(
        UiState(
            ratio = FrameRatio.byName(prefs.getString(KEY_RATIO, null)),
            flashMode = prefs.getInt(KEY_FLASH, ImageCapture.FLASH_MODE_OFF),
            lensFacing = prefs.getInt(KEY_LENS, CameraSelector.LENS_FACING_BACK),
            showGrid = prefs.getBoolean(KEY_GRID, false),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val looks = try {
                repo.allLooks()
            } catch (e: Exception) {
                Log.e(TAG, "Could not load looks", e)
                emptyList()
            }
            _state.update { it.copy(looks = looks) }
            val wanted = prefs.getString(KEY_LOOK, DEFAULT_LOOK)
            (looks.firstOrNull { it.id == wanted } ?: looks.firstOrNull())?.let { selectLook(it) }
            loadLastPhoto()
        }
    }

    // ---- looks ------------------------------------------------------------------------------

    fun selectLook(look: Look) {
        prefs.edit { putString(KEY_LOOK, look.id) }
        val film = FilmParams.fromJson(prefs.getString(KEY_FILM + look.id, null), look.defaults)
        _state.update { it.copy(look = look, film = film, lut = if (it.look?.id == look.id) it.lut else null) }
        viewModelScope.launch {
            try {
                val lut = repo.lut(look)
                _state.update { s -> if (s.look?.id == look.id) s.copy(lut = lut) else s }
            } catch (e: Exception) {
                Log.e(TAG, "Could not load ${look.id}", e)
                showMessage("Couldn't load ${look.name}")
            }
        }
    }

    fun importLut(uri: Uri) {
        viewModelScope.launch {
            try {
                val look = repo.import(uri)
                _state.update { it.copy(looks = repo.allLooks()) }
                selectLook(look)
                showMessage("Imported ${look.name}")
            } catch (e: IOException) {
                showMessage("Not a usable .cube LUT: ${e.message}")
            } catch (e: Exception) {
                Log.e(TAG, "Import failed", e)
                showMessage("Import failed")
            }
        }
    }

    fun deleteLook(look: Look) {
        if (look.builtIn) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repo.delete(look) }
            prefs.edit { remove(KEY_FILM + look.id) }
            val looks = repo.allLooks()
            _state.update { it.copy(looks = looks, thumbnails = it.thumbnails - look.id) }
            if (_state.value.look?.id == look.id) looks.firstOrNull()?.let { selectLook(it) }
        }
    }

    /** Builds a thumbnail of every look from a clean still of the current scene. */
    fun makeThumbnails(snapshot: Bitmap) {
        thumbJob?.cancel()
        thumbJob = viewModelScope.launch(Dispatchers.Default) {
            for (look in _state.value.looks) {
                val lut = try {
                    repo.lut(look)
                } catch (e: Exception) {
                    continue
                }
                val img = lut.applyTo(snapshot).asImageBitmap()
                _state.update { it.copy(thumbnails = it.thumbnails + (look.id to img)) }
            }
        }
    }

    // ---- settings ---------------------------------------------------------------------------

    fun updateFilm(film: FilmParams) {
        val look = _state.value.look ?: return
        _state.update { it.copy(film = film) }
        prefs.edit { putString(KEY_FILM + look.id, film.toJson()) }
    }

    fun resetFilm() {
        val look = _state.value.look ?: return
        prefs.edit { remove(KEY_FILM + look.id) }
        _state.update { it.copy(film = look.defaults) }
    }

    fun setRatio(ratio: FrameRatio) {
        prefs.edit { putString(KEY_RATIO, ratio.name) }
        _state.update { it.copy(ratio = ratio) }
    }

    fun setFlash(mode: Int) {
        prefs.edit { putInt(KEY_FLASH, mode) }
        _state.update { it.copy(flashMode = mode) }
    }

    fun setLensFacing(facing: Int) {
        prefs.edit { putInt(KEY_LENS, facing) }
        _state.update { it.copy(lensFacing = facing) }
    }

    fun toggleGrid() {
        val v = !_state.value.showGrid
        prefs.edit { putBoolean(KEY_GRID, v) }
        _state.update { it.copy(showGrid = v) }
    }

    fun togglePanel(panel: Panel) = _state.update { it.copy(panel = if (it.panel == panel) Panel.NONE else panel) }

    fun closePanel() = _state.update { it.copy(panel = Panel.NONE) }

    // ---- capture ----------------------------------------------------------------------------

    /** True if another shot can be accepted (developing is memory hungry, so cap the queue). */
    fun canShoot(): Boolean = _state.value.developing < MAX_IN_FLIGHT

    /** Called right when the shutter fires, so the queue limit holds even before the JPEG arrives. */
    fun beginShot() = _state.update { it.copy(developing = it.developing + 1) }

    fun shotFailed(e: Exception) {
        _state.update { it.copy(developing = max(0, it.developing - 1)) }
        Log.e(TAG, "Capture failed", e)
        showMessage("Capture failed: ${e.message ?: e.javaClass.simpleName}")
    }

    /**
     * Develops and saves a shot.
     * @param aspect frame aspect in the photo's upright orientation (inverted for portrait shots)
     */
    fun develop(photo: CapturedPhoto, aspect: Float) {
        val s = _state.value
        val film = s.film
        val lut = s.lut
        val lookName = s.look?.name ?: "Frames"
        val ratioText = s.ratio.label + ":1"
        viewModelScope.launch(Dispatchers.Default) {
            val app = getApplication<Application>()
            try {
                val decoded = BitmapFactory.decodeByteArray(photo.jpeg, 0, photo.jpeg.size)
                    ?: throw IOException("Could not decode the photo")
                val developed = try {
                    darkroom.develop(decoded, photo.rotationDegrees, aspect, film, lut, Random.nextInt())
                } finally {
                    decoded.recycle()
                }
                val uri = withContext(Dispatchers.IO) {
                    PhotoSaver.save(app, developed, photo.jpeg, "$lookName | $ratioText | shot with Frames")
                }
                val thumb = scaledThumb(developed)
                developed.recycle()
                _state.update { it.copy(lastPhoto = uri, lastThumb = thumb) }
            } catch (t: Throwable) {
                Log.e(TAG, "Developing failed", t)
                try {
                    val uri = withContext(Dispatchers.IO) { PhotoSaver.saveOriginal(app, photo.jpeg) }
                    _state.update { it.copy(lastPhoto = uri) }
                    showMessage("Saved the unprocessed photo (developing failed)")
                } catch (e: Exception) {
                    showMessage("Could not save the photo")
                }
            } finally {
                _state.update { it.copy(developing = max(0, it.developing - 1)) }
            }
        }
    }

    private fun scaledThumb(src: Bitmap): ImageBitmap {
        val w = THUMB_SIZE
        val h = max(1, (src.height * w.toFloat() / src.width).roundToInt())
        return Bitmap.createScaledBitmap(src, w, h, true).asImageBitmap()
    }

    private suspend fun loadLastPhoto() {
        val app = getApplication<Application>()
        val (uri, thumb) = withContext(Dispatchers.IO) {
            val u = PhotoSaver.latest(app)
            u to u?.let { PhotoSaver.thumbnail(app, it, THUMB_SIZE) }
        }
        if (uri != null) _state.update { it.copy(lastPhoto = uri, lastThumb = thumb?.asImageBitmap()) }
    }

    // ---- messages ---------------------------------------------------------------------------

    fun showMessage(text: String) = _state.update { it.copy(message = text) }

    fun messageShown() = _state.update { it.copy(message = null) }

    private companion object {
        const val TAG = "FramesVM"
        const val KEY_LOOK = "look"
        const val KEY_FILM = "film."
        const val KEY_RATIO = "ratio"
        const val KEY_FLASH = "flash"
        const val KEY_LENS = "lens"
        const val KEY_GRID = "grid"
        const val DEFAULT_LOOK = "natural"
        const val MAX_IN_FLIGHT = 2
        const val THUMB_SIZE = 240
    }
}
