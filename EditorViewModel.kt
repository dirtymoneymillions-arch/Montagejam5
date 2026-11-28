package com.beateditor

import android.app.Application
import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    var videos by mutableStateOf(listOf<VideoItem>())
    var segments by mutableStateOf(listOf<Segment>())
    var selected by mutableIntStateOf(-1)
    var song by mutableStateOf<SongInfo?>(null)

    var quality by mutableStateOf("Pro")
    var mode by mutableStateOf(MODE_SONG)
    var songVol by mutableFloatStateOf(1f)
    var origVol by mutableFloatStateOf(0.5f)
    var aura by mutableStateOf(false)
    var useSpeed by mutableStateOf(true)
    var maxLen by mutableFloatStateOf(0f)           // 0 = whole song

    var status by mutableStateOf("Add videos and a song, then tap Auto montage.")
    var busy by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)

    var previewFile by mutableStateOf<File?>(null)
    var previewVersion by mutableIntStateOf(0)
    private var previewKey = 0

    private val ctx get() = getApplication<Application>()

    // ---------- helpers ----------
    private fun launchBusy(label: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true; progress = 0f
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { status = "$label failed: ${e.message}" }
            finally { busy = false }
        }
    }

    private fun displayName(uri: Uri): String =
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && i >= 0) c.getString(i) else null
        } ?: "file"

    private fun probe(uri: Uri): VideoItem {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            fun meta(k: Int) = r.extractMetadata(k)?.toLongOrNull() ?: 0L
            var w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            var h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val rot = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt()
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            return VideoItem(uri, displayName(uri), meta(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0, w, h)
        } finally { r.release() }
    }

    // ---------- importing ----------
    fun addVideos(uris: List<Uri>) = launchBusy("Import") {
        status = "Reading videos..."
        val items = withContext(Dispatchers.IO) { uris.map { probe(it) } }
        videos = videos + items.filter { it.duration > 0.5 && it.width > 0 }
        status = "${videos.size} video(s) ready."
    }

    fun removeVideo(i: Int) {
        if (i !in videos.indices || segments.any { it.src == i }) {
            status = "That video is used on the timeline. Delete its clips first."; return
        }
        videos = videos.toMutableList().also { it.removeAt(i) }
        segments = segments.map { if (it.src > i) it.copy(src = it.src - 1) else it }
    }

    fun setSong(uri: Uri) = launchBusy("Song analysis") {
        status = "Analyzing the song..."
        val info = withContext(Dispatchers.Default) {
            val r = MediaMetadataRetriever()
            val dur = try {
                r.setDataSource(ctx, uri)
                (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
            } finally { r.release() }
            SongInfo(uri, displayName(uri), dur, BeatAnalyzer.analyze(ctx, uri))
        }
        song = info
        status = "Song ready: ${info.song.beats.size} beats found."
    }

    // ---------- editing ----------
    fun autoMontage() {
        val s = song
        if (videos.isEmpty() || s == null) { status = "Add at least one video and a song first."; return }
        launchBusy("Montage") {
            val segs = withContext(Dispatchers.Default) {
                autoMontage(videos.map { it.duration }, s.song, maxLen.toDouble(), useSpeed, aura)
            }
            segments = segs; selected = -1
            status = "Timeline filled with ${segs.size} clips. Tap Preview to watch it."
        }
    }

    fun addWholeVideos() {
        segments = segments + videos.mapIndexed { i, v -> Segment(0.0, v.duration, src = i) }
        status = "Added ${videos.size} clip(s)."
    }

    fun update(i: Int, f: (Segment) -> Segment) {
        if (i in segments.indices) segments = segments.toMutableList().also { it[i] = f(it[i]) }
    }

    fun splitSelected() {
        val i = selected
        segments.getOrNull(i)?.let { s ->
            segments.splitAt(i, s.duration / 2)?.let { segments = it } ?: run { status = "Clip is too short to split." }
        }
    }

    fun deleteSelected() {
        if (selected in segments.indices) {
            segments = segments.toMutableList().also { it.removeAt(selected) }
            selected = -1
        }
    }

    fun moveSelected(d: Int) {
        if (selected in segments.indices && selected + d in segments.indices) {
            segments = segments.move(selected, d); selected += d
        }
    }

    // ---------- render ----------
    private fun opts(preview: Boolean) = RenderOpts(preview, quality, mode, songVol, origVol, aura)

    private fun currentKey() =
        listOf(segments, song?.uri, quality, mode, songVol, origVol, aura).hashCode()

    val previewIsCurrent get() = previewFile?.exists() == true && previewKey == currentKey()

    fun preview(force: Boolean = false) {
        if (segments.isEmpty()) { status = "The timeline is empty."; return }
        if (!force && previewIsCurrent) { previewVersion++; status = "Replaying the saved preview."; return }
        val key = currentKey()
        launchBusy("Preview") {
            status = "Building a preview..."
            val f = File(ctx.cacheDir, "preview.mp4")
            Exporter.render(ctx, videos, segments, song, opts(true), f) { progress = it }
            previewFile = f; previewKey = key; previewVersion++
            status = "Preview ready."
        }
    }

    fun export() {
        if (segments.isEmpty()) { status = "Nothing to export."; return }
        launchBusy("Export") {
            status = "Exporting with the hardware encoder..."
            val f = File(ctx.cacheDir, "export.mp4")
            Exporter.render(ctx, videos, segments, song, opts(false), f) { progress = it }
            val name = withContext(Dispatchers.IO) { saveToMovies(f) }
            f.delete()
            status = "Done! Saved to Movies/BeatEditor/$name"
        }
    }

    private fun saveToMovies(src: File): String {
        val name = "BeatEdit_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/BeatEditor")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val res = ctx.contentResolver
        val uri = res.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create the output file")
        res.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o, 1 shl 16) } }
        values.clear(); values.put(MediaStore.Video.Media.IS_PENDING, 0)
        res.update(uri, values, null, null)
        return name
    }
}
