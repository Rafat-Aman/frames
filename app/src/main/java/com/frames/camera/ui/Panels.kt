package com.frames.camera.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frames.camera.camera.CameraState
import com.frames.camera.look.FilmParams
import com.frames.camera.look.FrameRatio
import com.frames.camera.look.Look
import java.util.Locale
import kotlin.math.roundToInt

@Composable
private fun PanelTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Muted, fontSize = 10.sp, fontFamily = Mono, letterSpacing = 2.sp, modifier = modifier)
}

@Composable
fun LookPanel(
    state: UiState,
    onSelect: (Look) -> Unit,
    onImport: () -> Unit,
    onDelete: (Look) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().background(PanelBg).padding(vertical = 10.dp)) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            PanelTitle("LOOKS")
            Spacer(Modifier.width(12.dp))
            Text(
                state.look?.description ?: "",
                color = Paper.copy(alpha = 0.75f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.looks, key = { it.id }) { look ->
                LookCard(
                    look = look,
                    selected = look.id == state.look?.id,
                    thumb = state.thumbnails[look.id],
                    onClick = { onSelect(look) },
                    onLongClick = { if (!look.builtIn) onDelete(look) },
                )
            }
            item(key = "import") { ImportCard(onImport) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LookCard(look: Look, selected: Boolean, thumb: ImageBitmap?, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.width(112.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .background(Color(0xFF222222))
                .border(if (selected) 2.dp else 1.dp, if (selected) Amber else Hairline, shape),
        ) {
            if (thumb != null) {
                Image(thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Text(
            look.name.uppercase(),
            color = if (selected) Amber else Paper,
            fontSize = 11.sp,
            fontFamily = Mono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (!look.builtIn) Text("CUSTOM", color = Muted, fontSize = 8.sp, fontFamily = Mono)
    }
}

@Composable
private fun ImportCard(onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.width(112.dp).clickable(onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).border(1.dp, Hairline, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text("+", color = Paper, fontSize = 26.sp, fontFamily = Mono)
        }
        Text("IMPORT .CUBE", color = Paper, fontSize = 11.sp, fontFamily = Mono, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun FramePanel(selected: FrameRatio, onSelect: (FrameRatio) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(PanelBg).padding(vertical = 10.dp)) {
        PanelTitle("FRAME", Modifier.padding(horizontal = 14.dp))
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(FrameRatio.entries, key = { it.name }) { r ->
                val on = r == selected
                val shape = RoundedCornerShape(8.dp)
                Column(
                    Modifier
                        .width(84.dp)
                        .clip(shape)
                        .border(1.dp, if (on) Amber else Hairline, shape)
                        .clickable { onSelect(r) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) {
                        val w = minOf(52f, 30f * r.value)
                        Box(Modifier.size(width = w.dp, height = (w / r.value).dp).border(1.5.dp, if (on) Amber else Paper))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("${r.label}:1", color = if (on) Amber else Paper, fontSize = 12.sp, fontFamily = Mono)
                    Text(r.title.uppercase(), color = Muted, fontSize = 8.sp, fontFamily = Mono, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun FilmPanel(
    lookName: String,
    film: FilmParams,
    camera: CameraState,
    showGrid: Boolean,
    onFilm: (FilmParams) -> Unit,
    onReset: () -> Unit,
    onExposure: (Int) -> Unit,
    onGrid: () -> Unit,
    modifier: Modifier = Modifier,
) {
    fun pct(v: Float) = "${(v * 100).roundToInt()}"
    Column(
        modifier
            .width(296.dp)
            .fillMaxHeight()
            .background(PanelBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelTitle("FILM · ${lookName.uppercase()}", Modifier.weight(1f))
            Text(
                "RESET",
                color = Amber,
                fontSize = 11.sp,
                fontFamily = Mono,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onReset).padding(6.dp),
            )
        }
        if (camera.evSupported && camera.evMax > camera.evMin) {
            val ev = camera.evIndex * camera.evStep
            FilmSlider(
                "Exposure",
                camera.evIndex.toFloat(),
                String.format(Locale.US, "%+.1f EV", ev),
                range = camera.evMin.toFloat()..camera.evMax.toFloat(),
                steps = (camera.evMax - camera.evMin - 1).coerceAtLeast(0),
            ) { onExposure(it.roundToInt()) }
        }
        FilmSlider("Look strength", film.lookStrength, pct(film.lookStrength)) { onFilm(film.copy(lookStrength = it)) }
        FilmSlider("Grain", film.grain, pct(film.grain)) { onFilm(film.copy(grain = it)) }
        FilmSlider("Grain size", film.grainSize, pct(film.grainSize)) { onFilm(film.copy(grainSize = it)) }
        FilmSlider("Halation", film.halation, pct(film.halation)) { onFilm(film.copy(halation = it)) }
        FilmSlider("Bloom", film.bloom, pct(film.bloom)) { onFilm(film.copy(bloom = it)) }
        FilmSlider("Vignette", film.vignette, pct(film.vignette)) { onFilm(film.copy(vignette = it)) }
        FilmSlider("Softness", film.softness, pct(film.softness)) { onFilm(film.copy(softness = it)) }
        FilmSlider("Aberration", film.aberration, pct(film.aberration)) { onFilm(film.copy(aberration = it)) }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("FRAME GUIDES", color = Muted, fontSize = 10.sp, fontFamily = Mono, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = showGrid,
                onCheckedChange = { onGrid() },
                colors = SwitchDefaults.colors(checkedTrackColor = Amber, checkedThumbColor = Color.Black),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Settings are saved per look. Volume keys also take a photo.",
            color = Muted,
            fontSize = 10.sp,
        )
    }
}
