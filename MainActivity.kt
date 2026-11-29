package com.beateditor

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

private val BG = Color(0xFF121218)
private val PANEL = Color(0xFF1C1C26)
private val ACCENT = Color(0xFFFF3D71)
private val SEG = listOf(0xFF3B82F6, 0xFF8B5CF6, 0xFF14B8A6, 0xFFF59E0B, 0xFFEC4899, 0xFF22C55E).map { Color(it) }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = ACCENT, background = BG, surface = PANEL)) {
                EditorScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: EditorViewModel = viewModel()) {
    val ctx = LocalContext.current
    val view = LocalView.current
    view.keepScreenOn = vm.busy                       // don't sleep mid-export

    val pickVideos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) vm.addVideos(uris)
    }
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.setSong(it) }
    }

    val exo = remember { ExoPlayer.Builder(ctx).build() }
    DisposableEffect(Unit) { onDispose { exo.release() } }
    LaunchedEffect(vm.previewVersion) {
        vm.previewFile?.takeIf { it.exists() }?.let {
            exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(it)))
            exo.prepare(); exo.playWhenReady = true
        }
    }

    Column(
        Modifier.fillMaxSize().background(BG).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AndroidView(
            factory = { PlayerView(it).apply { player = exo } },
            modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(10.dp)).background(Color.Black)
        )
        Text(vm.status, color = Color(0xFF8A8AA0), fontSize = 13.sp)
        if (vm.busy) LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                pickVideos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            }, enabled = !vm.busy, modifier = Modifier.weight(1f)) { Text("Videos (${vm.videos.size})") }
            OutlinedButton(onClick = { pickSong.launch(arrayOf("audio/*")) },
                enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                Text(vm.song?.name?.take(14) ?: "Song")
            }
            Button(onClick = { vm.autoMontage() }, enabled = !vm.busy,
                colors = ButtonDefaults.buttonColors(containerColor = ACCENT), modifier = Modifier.weight(1f)) {
                Text("Auto montage")
            }
        }

        if (vm.videos.isNotEmpty() || vm.song != null) {
            Panel("Imported files") {
                vm.videos.forEachIndexed { i, v ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(v.name.take(28), fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        OutlinedButton(onClick = { vm.removeVideo(i) }, enabled = !vm.busy) { Text("Remove", fontSize = 12.sp) }
                    }
                }
                vm.song?.let { sg ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Song: " + sg.name.take(22), fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        OutlinedButton(onClick = { vm.removeSong() }, enabled = !vm.busy) { Text("Remove", fontSize = 12.sp) }
                    }
                }
                if (vm.videos.size > 1)
                    OutlinedButton(onClick = { vm.clearVideos() }, enabled = !vm.busy) { Text("Remove all videos", fontSize = 12.sp) }
            }
        }

        Panel("Auto options") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(vm.useSpeed, { vm.useSpeed = it }); Spacer(Modifier.width(8.dp)); Text("Slow-mo / speed-ups")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(vm.aura, { vm.aura = it }); Spacer(Modifier.width(8.dp)); Text("Aura look")
            }
            Text("Max length: " + if (vm.maxLen < 1f) "whole song" else "${vm.maxLen.toInt()} s", fontSize = 13.sp)
            Slider(vm.maxLen, { vm.maxLen = it }, valueRange = 0f..120f)
        }

        // ----- timeline -----
        Text("Timeline  (${"%.1f".format(vm.segments.total())} s)", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        if (vm.segments.isEmpty() && vm.videos.isNotEmpty())
            OutlinedButton(onClick = { vm.addWholeVideos() }) { Text("Add full videos to timeline") }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            itemsIndexed(vm.segments) { i, s ->
                val sel = i == vm.selected
                Box(
                    Modifier.width((s.duration * 36).dp.coerceIn(30.dp, 220.dp)).height(54.dp)
                        .clip(RoundedCornerShape(6.dp)).background(SEG[s.src % SEG.size])
                        .then(if (sel) Modifier.border(2.dp, Color.White, RoundedCornerShape(6.dp)) else Modifier)
                        .clickable { vm.selected = i },
                    contentAlignment = Alignment.BottomStart
                ) {
                    Text(if (s.effect == "None") "%.1fs".format(s.duration) else s.effect.take(6),
                        fontSize = 10.sp, color = Color.White, modifier = Modifier.padding(3.dp), maxLines = 1)
                }
            }
        }

        vm.segments.getOrNull(vm.selected)?.let { s ->
            val i = vm.selected
            val dur = vm.videos.getOrNull(s.src)?.duration ?: s.srcEnd
            Panel("Clip ${i + 1}") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(EFFECTS) { _, e ->
                        FilterChip(selected = s.effect == e, onClick = { vm.update(i) { it.copy(effect = e) } },
                            label = { Text(e, fontSize = 12.sp) })
                    }
                }
                Text(
                    if (s.speedEnd == null) "Speed: ${"%.2f".format(s.speed)}x"
                    else "Ramp: ${"%.1f".format(s.speed)}x to ${"%.1f".format(s.speedEnd)}x",
                    fontSize = 13.sp
                )
                Slider(s.speed.toFloat(), { v -> vm.update(i) { it.copy(speed = v.toDouble(), speedEnd = null) } },
                    valueRange = 0.25f..3f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ vm.update(i) { it.copy(speed = 0.5, speedEnd = 1.5) } }) { Text("Slow to fast ramp", fontSize = 12.sp) }
                    OutlinedButton({ vm.update(i) { it.copy(speed = 1.0, speedEnd = null) } }) { Text("Normal", fontSize = 12.sp) }
                }
                Text("Trim: ${"%.1f".format(s.srcStart)}s to ${"%.1f".format(s.srcEnd)}s of the video", fontSize = 13.sp)
                RangeSlider(
                    value = s.srcStart.toFloat()..s.srcEnd.toFloat(),
                    onValueChange = { r ->
                        if (r.endInclusive - r.start >= MIN_LEN)
                            vm.update(i) { it.copy(srcStart = r.start.toDouble(), srcEnd = r.endInclusive.toDouble()) }
                    },
                    valueRange = 0f..dur.toFloat().coerceAtLeast(0.2f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ vm.moveSelected(-1) }) { Text("◀") }
                    OutlinedButton({ vm.moveSelected(1) }) { Text("▶") }
                    OutlinedButton({ vm.splitSelected() }) { Text("Split") }
                    OutlinedButton({ vm.deleteSelected() }) { Text("Delete") }
                }
            }
        }

        // ----- sound + quality -----
        Panel("Sound and quality") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(MODE_SONG, MODE_BOTH).forEach { m ->
                    FilterChip(selected = vm.mode == m, onClick = { vm.mode = m }, label = { Text(m, fontSize = 12.sp) })
                }
                Spacer(Modifier.weight(1f))
                listOf("Low", "Pro").forEach { q ->
                    FilterChip(selected = vm.quality == q, onClick = { vm.quality = q }, label = { Text(q, fontSize = 12.sp) })
                }
            }
            Text("Song volume", fontSize = 13.sp)
            Slider(vm.songVol, { vm.songVol = it }, valueRange = 0f..1f)
            Text("Video's own sound", fontSize = 13.sp)
            Slider(vm.origVol, { vm.origVol = it }, valueRange = 0f..1f)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ vm.preview() }, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                Text(if (vm.previewFile != null && !vm.previewIsCurrent) "Update preview" else "Preview")
            }
            OutlinedButton({ vm.preview(force = true) }, enabled = !vm.busy) { Text("Redo") }
            Button({ vm.export() }, enabled = !vm.busy,
                colors = ButtonDefaults.buttonColors(containerColor = ACCENT), modifier = Modifier.weight(1f)) {
                Text("Export")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(PANEL).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 14.sp)
        content()
    }
}
