package com.frames.camera.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frames.camera.camera.CameraController
import com.frames.camera.camera.CameraState
import com.frames.camera.gl.FrameMath
import com.frames.camera.gl.PreviewRenderer
import com.frames.camera.look.Look
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun CameraScreen(vm: CameraViewModel, shutterRequests: SharedFlow<Unit>) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by vm.state.collectAsStateWithLifecycle()

    val renderer = remember { PreviewRenderer(vm.shaders) }
    val camera = remember { CameraController(context, lifecycleOwner, renderer) }
    val cam by camera.state.collectAsStateWithLifecycle()
    val glView = remember { arrayOfNulls<GLSurfaceView>(1) }

    var viewfinder by remember { mutableStateOf<Rect?>(null) }
    var focusPoint by remember { mutableStateOf(Offset.Zero) }
    var focusKey by remember { mutableIntStateOf(0) }
    var shutterKey by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<Look?>(null) }

    // ---- camera, renderer and GL view wiring ----
    DisposableEffect(Unit) {
        renderer.callbacks = object : PreviewRenderer.Callbacks {
            override fun onSurfaceTextureReady(texture: SurfaceTexture) = camera.onSurfaceTextureReady()
            override fun requestRender() {
                glView[0]?.requestRender()
            }
        }
        onDispose {
            renderer.callbacks = null
            camera.shutdown()
        }
    }
    LaunchedEffect(Unit) {
        try {
            camera.start(state.lensFacing, state.flashMode)
        } catch (e: Exception) {
            vm.showMessage("Camera unavailable: ${e.message}")
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView[0]?.onResume()
                Lifecycle.Event.ON_PAUSE -> glView[0]?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Display rotation. Flipping between the two landscape orientations is a 180 degree turn
    // with no configuration change, so it is only visible through the DisplayListener. The
    // rotation is read from the raw display: the activity's own Display object can still
    // report the old rotation while that callback runs.
    DisposableEffect(Unit) {
        val dm = context.getSystemService(DisplayManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        val displayId = activityDisplayId(context)
        fun update() {
            val rotation = dm.getDisplay(displayId)?.rotation ?: displayRotation(context)
            camera.setDisplayRotation(rotation)
            renderer.displayRotationDegrees = rotation * 90
            glView[0]?.requestRender()
        }
        update()
        val recheck = Runnable { update() }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) {
                if (id != displayId) return
                update()
                handler.removeCallbacks(recheck)
                handler.postDelayed(recheck, 300)  // in case the rotation lands a moment later
            }
        }
        dm.registerDisplayListener(listener, handler)
        onDispose {
            handler.removeCallbacks(recheck)
            dm.unregisterDisplayListener(listener)
        }
    }

    // How the phone is physically held: decides which way up the saved photo is.
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val current = camera.physicalRotation
                val currentDeg = (360 - current * 90) % 360  // rotation constant -> device angle
                val diff = abs(((orientation - currentDeg + 540) % 360) - 180)
                if (diff < 55) return  // hysteresis around the current orientation
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                camera.setPhysicalRotation(rotation)
            }
        }
        camera.setPhysicalRotation(displayRotation(context))
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }

    // ---- frame geometry ----
    val aspect = state.ratio.value
    val vf = viewfinder
    val frame: FloatArray? = vf?.let { FrameMath.fit(it.width, it.height, aspect) }
    val frameOnScreen = if (vf != null && frame != null) {
        android.graphics.Rect(
            (vf.left + frame[0]).roundToInt(),
            (vf.top + frame[1]).roundToInt(),
            (vf.left + frame[0] + frame[2]).roundToInt(),
            (vf.top + frame[1] + frame[3]).roundToInt(),
        )
    } else {
        null
    }
    SideEffect {
        renderer.viewState = PreviewRenderer.ViewState(state.film, state.lut, aspect, frameOnScreen)
        glView[0]?.requestRender()
    }

    // ---- actions ----
    val shoot by rememberUpdatedState {
        if (!cam.ready) return@rememberUpdatedState
        if (!vm.canShoot()) {
            vm.showMessage("Still developing…")
            return@rememberUpdatedState
        }
        vm.beginShot()
        shutterKey++
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        // Held in portrait (while the UI stays landscape) the frame is tall in the photo.
        val sideways = abs(camera.displayRotation - camera.physicalRotation) % 2 == 1
        val photoAspect = if (sideways) 1f / state.ratio.value else state.ratio.value
        camera.takePicture(
            onResult = { vm.develop(it, photoAspect) },
            onError = { vm.shotFailed(it) },
        )
    }
    LaunchedEffect(shutterRequests) { shutterRequests.collect { shoot() } }

    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.messageShown()
        }
    }
    LaunchedEffect(state.panel, state.ratio, state.looks.size) {
        if (state.panel == Panel.LOOKS) {
            delay(120)
            renderer.requestSnapshot { vm.makeThumbnails(it) }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importLut(it) }
    }

    // ---- layout ----
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    preserveEGLContextOnPause = true
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                }.also { glView[0] = it }
            },
            modifier = Modifier.fillMaxSize(),
        )

        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            // Left rail: look, frame, film, flash, grid
            Column(
                Modifier.width(96.dp).fillMaxHeight().padding(vertical = 10.dp, horizontal = 4.dp),
                verticalArrangement = Arrangement.SpaceEvenly,
            ) {
                RailButton("LOOK", state.look?.name ?: "—", state.panel == Panel.LOOKS) { vm.togglePanel(Panel.LOOKS) }
                RailButton("FRAME", state.ratio.label, state.panel == Panel.FRAME) { vm.togglePanel(Panel.FRAME) }
                RailButton("FILM", "Tune", state.panel == Panel.FILM) { vm.togglePanel(Panel.FILM) }
                if (cam.hasFlash) {
                    RailButton("FLASH", flashLabel(state.flashMode), state.flashMode != ImageCapture.FLASH_MODE_OFF) {
                        val next = nextFlash(state.flashMode)
                        vm.setFlash(next)
                        camera.setFlash(next)
                    }
                }
            }

            // Viewfinder
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onGloballyPositioned { viewfinder = it.boundsInWindow() }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) camera.setZoom(camera.state.value.zoom * zoom)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            if (vm.state.value.panel != Panel.NONE) {
                                vm.closePanel()
                                return@detectTapGestures
                            }
                            val box = viewfinder ?: return@detectTapGestures
                            val f = FrameMath.fit(box.width, box.height, vm.state.value.ratio.value)
                            val fx = (pos.x - f[0]) / f[2]
                            val fy = (pos.y - f[1]) / f[3]
                            if (fx !in 0f..1f || fy !in 0f..1f) return@detectTapGestures
                            renderer.frameToBuffer(fx, fy)?.let { camera.focusAt(it) }
                            focusPoint = pos
                            focusKey++
                        }
                    },
            ) {
                if (frame != null) {
                    FrameOverlays(
                        frame = frame,
                        state = state,
                        zoom = cam.zoom,
                        evText = if (cam.evSupported && cam.evIndex != 0) {
                            String.format(Locale.US, "%+.1f EV", cam.evIndex * cam.evStep)
                        } else {
                            null
                        },
                        onZoomTap = { camera.setZoom(if (cam.zoom < 1.5f) 2f else 1f) },
                        shutterKey = shutterKey,
                    )
                }
                FocusRing(focusPoint, focusKey)
                Panels(
                    state = state,
                    cam = cam,
                    vm = vm,
                    onImport = { importLauncher.launch(arrayOf("*/*")) },
                    onDelete = { pendingDelete = it },
                    onExposure = camera::setExposureIndex,
                )
            }

            // Right rail: lens, shutter, last photo
            Column(
                Modifier.width(104.dp).fillMaxHeight().padding(vertical = 14.dp, horizontal = 6.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (cam.hasFrontCamera) {
                    RailButton("LENS", if (camera.lensFacing == CameraSelector.LENS_FACING_FRONT) "Front" else "Back", false) {
                        camera.switchCamera()
                        vm.setLensFacing(camera.lensFacing)
                    }
                } else {
                    Spacer(Modifier.height(40.dp))
                }
                ShutterButton(busy = state.developing > 0, enabled = cam.ready) { shoot() }
                GalleryThumb(state.lastThumb, state.developing > 0) {
                    state.lastPhoto?.let { openPhoto(context, it) }
                }
            }
        }

        pendingDelete?.let { look ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text("Remove ${look.name}?") },
                text = { Text("The imported LUT is deleted from Frames. Photos already taken are not affected.") },
                confirmButton = {
                    TextButton(onClick = {
                        vm.deleteLook(look)
                        pendingDelete = null
                    }) { Text("Remove") }
                },
                dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
            )
        }
    }
}

/** The slide-in panels over the viewfinder. */
@Composable
private fun BoxScope.Panels(
    state: UiState,
    cam: CameraState,
    vm: CameraViewModel,
    onImport: () -> Unit,
    onDelete: (Look) -> Unit,
    onExposure: (Int) -> Unit,
) {
    AnimatedVisibility(
        visible = state.panel == Panel.LOOKS,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        LookPanel(state = state, onSelect = vm::selectLook, onImport = onImport, onDelete = onDelete)
    }
    AnimatedVisibility(
        visible = state.panel == Panel.FRAME,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        FramePanel(selected = state.ratio, onSelect = vm::setRatio)
    }
    AnimatedVisibility(
        visible = state.panel == Panel.FILM,
        enter = slideInHorizontally { it } + fadeIn(),
        exit = slideOutHorizontally { it } + fadeOut(),
        modifier = Modifier.align(Alignment.CenterEnd),
    ) {
        FilmPanel(
            lookName = state.look?.name ?: "",
            film = state.film,
            camera = cam,
            showGrid = state.showGrid,
            onFilm = vm::updateFilm,
            onReset = vm::resetFilm,
            onExposure = onExposure,
            onGrid = vm::toggleGrid,
        )
    }
}

/** Everything drawn around and on top of the cinema frame. [frame] is left, top, width, height in px. */
@Composable
private fun FrameOverlays(
    frame: FloatArray,
    state: UiState,
    zoom: Float,
    evText: String?,
    onZoomTap: () -> Unit,
    shutterKey: Int,
) {
    val density = LocalDensity.current
    val left = frame[0]
    val top = frame[1]
    val width = frame[2]
    val height = frame[3]
    val barDp = with(density) { top.toDp() }
    val frameWidthDp = with(density) { width.toDp() }
    val frameHeightDp = with(density) { height.toDp() }
    val roomy = barDp >= 22.dp

    // Shutter blink
    val blink = remember { Animatable(0f) }
    LaunchedEffect(shutterKey) {
        if (shutterKey > 0) {
            blink.snapTo(0.85f)
            blink.animateTo(0f, tween(280))
        }
    }

    Box(
        Modifier
            .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
            .size(frameWidthDp, frameHeightDp),
    ) {
        if (state.showGrid) {
            Canvas(Modifier.fillMaxSize()) {
                val c = Color.White.copy(alpha = 0.35f)
                val sw = 1.dp.toPx()
                for (i in 1..2) {
                    val x = size.width * i / 3f
                    val y = size.height * i / 3f
                    drawLine(c, Offset(x, 0f), Offset(x, size.height), sw)
                    drawLine(c, Offset(0f, y), Offset(size.width, y), sw)
                }
            }
        }
        if (blink.value > 0f) Box(Modifier.fillMaxSize().alpha(blink.value).background(Color.Black))
    }

    // Slate line above the frame (or tucked inside it when the letterbox bar is thin)
    val title = "${state.ratio.title.uppercase()} ${state.ratio.label}:1   ·   ${(state.look?.name ?: "").uppercase()}"
    if (state.panel != Panel.FILM) Text(
        title,
        color = Paper.copy(alpha = 0.9f),
        fontSize = 10.sp,
        fontFamily = Mono,
        letterSpacing = 1.5.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), 6f)),
        modifier = Modifier
            .offset {
                IntOffset(
                    left.roundToInt(),
                    if (roomy) (top / 2f - 7.dp.toPx()).roundToInt() else (top + 6.dp.toPx()).roundToInt(),
                )
            }
            .width(frameWidthDp),
    )

    // Zoom / exposure readout under the frame (hidden while a bottom panel covers it)
    if (state.panel == Panel.NONE || state.panel == Panel.FILM) Row(
        Modifier
            .offset {
                IntOffset(
                    left.roundToInt(),
                    if (roomy) (top + height + (top / 2f) - 12.dp.toPx()).roundToInt()
                    else (top + height - 30.dp.toPx()).roundToInt(),
                )
            }
            .width(frameWidthDp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            String.format(Locale.US, "%.1f×", zoom),
            color = if (zoom > 1.05f) Amber else Paper,
            fontSize = 11.sp,
            fontFamily = Mono,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x66000000))
                .clickable(onClick = onZoomTap)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
        if (evText != null) {
            Spacer(Modifier.width(10.dp))
            Text(evText, color = Amber, fontSize = 11.sp, fontFamily = Mono)
        }
    }
}

@Composable
private fun FocusRing(position: Offset, key: Int) {
    if (key == 0) return
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(key) {
        alpha.snapTo(1f)
        scale.snapTo(1.5f)
        launch { scale.animateTo(1f, tween(220)) }
        delay(1100)
        alpha.animateTo(0f, tween(300))
    }
    val density = LocalDensity.current
    val ringPx = with(density) { 64.dp.toPx() }
    Canvas(
        Modifier
            .offset { IntOffset((position.x - ringPx / 2).roundToInt(), (position.y - ringPx / 2).roundToInt()) }
            .size(64.dp)
            .graphicsLayer {
                this.alpha = alpha.value
                scaleX = scale.value
                scaleY = scale.value
            },
    ) {
        drawCircle(Amber, radius = size.minDimension / 2f - 2.dp.toPx(), style = Stroke(1.5.dp.toPx()))
    }
}

private fun flashLabel(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_AUTO -> "Auto"
    ImageCapture.FLASH_MODE_ON -> "On"
    else -> "Off"
}

private fun nextFlash(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
    else -> ImageCapture.FLASH_MODE_OFF
}

@Suppress("DEPRECATION")
private fun displayRotation(context: Context): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display.rotation
    } else {
        context.getSystemService(WindowManager::class.java).defaultDisplay.rotation
    }

@Suppress("DEPRECATION")
private fun activityDisplayId(context: Context): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display.displayId
    } else {
        context.getSystemService(WindowManager::class.java).defaultDisplay.displayId
    }

private fun openPhoto(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No gallery app found", Toast.LENGTH_SHORT).show()
    }
}
