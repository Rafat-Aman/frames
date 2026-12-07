package com.frames.camera.camera

import android.content.Context
import android.graphics.PointF
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.frames.camera.gl.PreviewRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A JPEG straight from the camera plus the rotation that makes it upright. */
class CapturedPhoto(val jpeg: ByteArray, val rotationDegrees: Int)

data class CameraState(
    val ready: Boolean = false,
    val zoom: Float = 1f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val hasFlash: Boolean = false,
    val hasFrontCamera: Boolean = false,
    val evSupported: Boolean = false,
    val evIndex: Int = 0,
    val evMin: Int = 0,
    val evMax: Int = 0,
    /** EV per index step. */
    val evStep: Float = 0f,
)

/**
 * CameraX glue. The preview goes into the [PreviewRenderer]'s SurfaceTexture (so the film
 * look can be applied live); stills come from ImageCapture at full sensor resolution.
 */
class CameraController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val renderer: PreviewRenderer,
) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null

    private val _state = MutableStateFlow(CameraState())
    val state: StateFlow<CameraState> = _state.asStateFlow()

    var lensFacing = CameraSelector.LENS_FACING_BACK
        private set
    var flashMode = ImageCapture.FLASH_MODE_OFF
        private set
    /** Surface.ROTATION_* of the display (the activity is landscape-only). */
    var displayRotation = Surface.ROTATION_90
        private set
    /** Surface.ROTATION_* of how the phone is physically held; decides photo orientation. */
    var physicalRotation = Surface.ROTATION_90
        private set

    private val surfaceProvider = Preview.SurfaceProvider { request ->
        val st = renderer.surfaceTexture
        if (st == null) {
            request.willNotProvideSurface()
            return@SurfaceProvider
        }
        val res = request.resolution
        st.setDefaultBufferSize(res.width, res.height)
        val surface = Surface(st)
        request.setTransformationInfoListener(mainExecutor) { info ->
            renderer.streamInfo = PreviewRenderer.StreamInfo(
                width = res.width,
                height = res.height,
                hasCameraTransform = info.hasCameraTransform(),
                rotationDegrees = info.rotationDegrees,
                mirroring = info.isMirroring,
            )
        }
        request.provideSurface(surface, mainExecutor) {
            surface.release()
            // A texture from a lost GL context is only safe to free once the camera lets go.
            if (st !== renderer.surfaceTexture) st.release()
        }
    }

    suspend fun start(initialLensFacing: Int, initialFlash: Int) {
        lensFacing = initialLensFacing
        flashMode = initialFlash
        provider = ProcessCameraProvider.awaitInstance(context)
        bind()
    }

    /** Called when the renderer has a (new) SurfaceTexture. */
    fun onSurfaceTextureReady() {
        val p = preview
        if (p != null && camera != null) p.setSurfaceProvider(mainExecutor, surfaceProvider) else bind()
    }

    private fun bind() {
        val p = provider ?: return
        if (renderer.surfaceTexture == null) return

        val back = CameraSelector.DEFAULT_BACK_CAMERA
        val front = CameraSelector.DEFAULT_FRONT_CAMERA
        val hasFront = runCatching { p.hasCamera(front) }.getOrDefault(false)
        if (lensFacing == CameraSelector.LENS_FACING_FRONT && !hasFront) lensFacing = CameraSelector.LENS_FACING_BACK
        val selector = if (lensFacing == CameraSelector.LENS_FACING_FRONT) front else back

        val previewUseCase = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build(),
            )
            .setTargetRotation(displayRotation)
            .build()
        previewUseCase.setSurfaceProvider(mainExecutor, surfaceProvider)

        // Up to ~12 MP 4:3: the full field of view, without the memory cost of 48/50 MP modes.
        val captureUseCase = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(4096, 3072), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                    )
                    .build(),
            )
            .setTargetRotation(physicalRotation)
            .setFlashMode(flashMode)
            .setJpegQuality(98)
            .build()

        try {
            camera?.cameraInfo?.zoomState?.removeObservers(lifecycleOwner)
            p.unbindAll()
            val cam = p.bindToLifecycle(lifecycleOwner, selector, previewUseCase, captureUseCase)
            camera = cam
            preview = previewUseCase
            imageCapture = captureUseCase
            val exposure = cam.cameraInfo.exposureState
            _state.update {
                it.copy(
                    ready = true,
                    hasFlash = cam.cameraInfo.hasFlashUnit(),
                    hasFrontCamera = hasFront,
                    evSupported = exposure.isExposureCompensationSupported,
                    evIndex = exposure.exposureCompensationIndex,
                    evMin = exposure.exposureCompensationRange.lower,
                    evMax = exposure.exposureCompensationRange.upper,
                    evStep = exposure.exposureCompensationStep.toFloat(),
                )
            }
            cam.cameraInfo.zoomState.observe(lifecycleOwner) { z ->
                _state.update { it.copy(zoom = z.zoomRatio, minZoom = z.minZoomRatio, maxZoom = z.maxZoomRatio) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Binding failed", e)
            _state.update { it.copy(ready = false) }
        }
    }

    fun switchCamera() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
        else CameraSelector.LENS_FACING_BACK
        bind()
    }

    fun setFlash(mode: Int) {
        flashMode = mode
        imageCapture?.flashMode = mode
    }

    fun setDisplayRotation(rotation: Int) {
        displayRotation = rotation
        preview?.targetRotation = rotation
    }

    fun setPhysicalRotation(rotation: Int) {
        if (rotation == physicalRotation) return
        physicalRotation = rotation
        imageCapture?.targetRotation = rotation
    }

    fun setZoom(ratio: Float) {
        val s = _state.value
        camera?.cameraControl?.setZoomRatio(ratio.coerceIn(s.minZoom, s.maxZoom))
    }

    fun setExposureIndex(index: Int) {
        val s = _state.value
        if (!s.evSupported) return
        val i = index.coerceIn(s.evMin, s.evMax)
        camera?.cameraControl?.setExposureCompensationIndex(i)
        _state.update { it.copy(evIndex = i) }
    }

    /** Focus and meter on a point given in camera buffer pixels. */
    fun focusAt(point: PointF) {
        val cam = camera ?: return
        val pre = preview ?: return
        val info = renderer.streamInfo ?: return
        val factory = SurfaceOrientedMeteringPointFactory(info.width.toFloat(), info.height.toFloat(), pre)
        val action = FocusMeteringAction.Builder(
            factory.createPoint(point.x, point.y),
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        ).setAutoCancelDuration(4, TimeUnit.SECONDS).build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun takePicture(onResult: (CapturedPhoto) -> Unit, onError: (Exception) -> Unit) {
        val capture = imageCapture ?: return onError(IllegalStateException("Camera is not ready"))
        capture.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    val photo = CapturedPhoto(bytes, image.imageInfo.rotationDegrees)
                    mainExecutor.execute { onResult(photo) }
                } catch (e: Exception) {
                    mainExecutor.execute { onError(e) }
                } finally {
                    image.close()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute { onError(exception) }
            }
        })
    }

    fun shutdown() {
        camera?.cameraInfo?.zoomState?.removeObservers(lifecycleOwner)
        provider?.unbindAll()
        camera = null
        preview = null
        imageCapture = null
        captureExecutor.shutdown()
    }

    private companion object {
        const val TAG = "FramesCamera"
    }
}
