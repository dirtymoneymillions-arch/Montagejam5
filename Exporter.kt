@file:OptIn(UnstableApi::class)

package com.beateditor

import android.content.Context
import android.graphics.Matrix
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class VideoItem(val uri: Uri, val name: String, val duration: Double, val width: Int, val height: Int)
data class SongInfo(val uri: Uri, val name: String, val duration: Double, val song: Song)

data class RenderOpts(
    val preview: Boolean,
    val quality: String,      // "Low" or "Pro"
    val mode: String,         // MODE_SONG or MODE_BOTH
    val songVol: Float,
    val origVol: Float,
    val aura: Boolean
)

/**
 * Renders the timeline with Media3 Transformer: hardware H.264 encoding, GPU effects,
 * no frame ever copied to the CPU. This replaces moviepy + ffmpeg + OpenCV.
 */
object Exporter {

    private fun canvas(first: VideoItem, o: RenderOpts): Pair<Int, Int> {
        val wantH = when {
            o.preview -> 360
            o.quality == "Low" -> 540
            else -> min(first.height, 1080)
        }
        val h = (min(wantH, first.height) / 2 * 2).coerceAtLeast(2)
        val w = ((first.width.toDouble() * h / first.height).roundToInt() / 2 * 2).coerceAtLeast(2)
        return w to h
    }

    private fun bitrate(o: RenderOpts) = when {
        o.preview -> 1_500_000
        o.quality == "Low" -> 2_500_000
        else -> 12_000_000
    }

    suspend fun render(
        context: Context, videos: List<VideoItem>, segments: List<Segment>,
        song: SongInfo?, opts: RenderOpts, out: File, onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.Main) {          // Transformer must be driven from a Looper thread
        require(segments.isNotEmpty()) { "Timeline is empty" }
        val (w, h) = canvas(videos[segments[0].src], opts)
        val hasSong = song != null
        val keepAudio = !hasSong || opts.mode == MODE_BOTH

        val items = segments.map { s -> buildItem(s, videos[s.src], w, h, opts, hasSong, keepAudio) }
        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences.add(EditedMediaItemSequence.Builder(items).build())

        if (song != null) {
            val startMs = min(song.song.beats.firstOrNull() ?: 0.0, max(0.0, song.duration - 1.0)) * 1000
            val endMs = min(startMs + segments.total() * 1000, song.duration * 1000)
            val mi = MediaItem.Builder().setUri(song.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs.toLong()).setEndPositionMs(endMs.toLong()).build())
                .build()
            val audioFx = ArrayList<AudioProcessor>()
            audioFx.add(SonicAudioProcessor().apply { setOutputSampleRateHz(48000) })
            if (opts.songVol != 1f) audioFx.add(volumeProcessor(opts.songVol))
            val songItem = EditedMediaItem.Builder(mi).setRemoveVideo(true)
                .setEffects(Effects(audioFx, emptyList())).build()
            sequences.add(EditedMediaItemSequence.Builder(listOf(songItem)).build())
        }
        val composition = Composition.Builder(sequences).build()

        out.delete()
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate(opts)).build())
            .build()

        coroutineScope {
            var transformer: Transformer? = null
            val poll = launch {
                val holder = ProgressHolder()
                while (true) {
                    val t = transformer
                    if (t != null && t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE)
                        onProgress(holder.progress / 100f)
                    delay(200)
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { cont ->
                    val t = Transformer.Builder(context)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setEncoderFactory(encoder)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(c: Composition, r: ExportResult) {
                                if (cont.isActive) cont.resumeWith(Result.success(Unit))
                            }
                            override fun onError(c: Composition, r: ExportResult, e: ExportException) {
                                if (cont.isActive) cont.resumeWith(Result.failure(e))
                            }
                        }).build()
                    transformer = t
                    cont.invokeOnCancellation { t.cancel() }
                    t.start(composition, out.absolutePath)
                }
                onProgress(1f)
            } finally {
                poll.cancel()
            }
        }
    }

    private fun buildItem(s: Segment, v: VideoItem, w: Int, h: Int, o: RenderOpts,
                          hasSong: Boolean, keepAudio: Boolean): EditedMediaItem {
        val mi = MediaItem.Builder().setUri(v.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs((s.srcStart * 1000).toLong())
                    .setEndPositionMs((s.srcEnd * 1000).toLong()).build())
            .build()

        val vfx = ArrayList<Effect>()
        vfx.add(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT))
        effectFor(s)?.let { vfx.add(it) }
        if (o.aura) {
            if (s.duration >= 0.8 && s.effect !in listOf("Zoom in", "Zoom out", "Zoom punch"))
                vfx.add(zoomEffect("push", s.duration))
            vfx.add(colorMatrix(0.85f, floatArrayOf(1.07f, 1.12f, 1.19f), -0.06f))   // darker, cooler, contrasty
        }

        val audioFx = ArrayList<AudioProcessor>()
        if (keepAudio) audioFx.add(SonicAudioProcessor().apply { setOutputSampleRateHz(48000) })
        val g = origGain(s, o.mode, o.origVol, hasSong)
        if (keepAudio && g != 1f) audioFx.add(volumeProcessor(g))

        val b = EditedMediaItem.Builder(mi).setEffects(Effects(audioFx, vfx))
        if (!keepAudio) b.setRemoveAudio(true)
        if (s.speed != 1.0 || s.speedEnd != null) b.setSpeed(SegSpeed(s))
        return b.build()
    }

    // ----- speed (constant or ramp), in 0.2 s steps of source time -----
    private class SegSpeed(val seg: Segment) : SpeedProvider {
        private val step = 0.2
        override fun getSpeed(timeUs: Long): Float {
            val x = (floor(timeUs / 1e6 / step) + 0.5) * step
            return seg.speedAtSource(x).toFloat()
        }
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
            if (seg.speedEnd == null) return C.TIME_UNSET
            val k = floor(timeUs / 1e6 / step).toLong() + 1
            return (k * step * 1e6).toLong()
        }
    }

    private class VolumeProcessor(private val volume: Float) : BaseAudioProcessor() {
        override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
            if (f.encoding == C.ENCODING_PCM_16BIT) f else AudioProcessor.AudioFormat.NOT_SET

        override fun queueInput(input: java.nio.ByteBuffer) {
            val out = replaceOutputBuffer(input.remaining()).order(java.nio.ByteOrder.nativeOrder())
            val inp = input.order(java.nio.ByteOrder.nativeOrder())
            while (inp.remaining() >= 2) {
                val v = (inp.short * volume).toInt().coerceIn(-32768, 32767)
                out.putShort(v.toShort())
            }
            out.flip()
        }
    }

    private fun volumeProcessor(g: Float): AudioProcessor = VolumeProcessor(g)

    private fun effectFor(s: Segment): Effect? {
        val dur = max(s.duration, 1e-6)
        return when (s.effect) {
            "Zoom in", "Zoom out", "Zoom punch" -> zoomEffect(s.effect, dur)
            "Black and white" -> colorMatrix(0f, floatArrayOf(1f, 1f, 1f), 0f)
            "White flash" -> RgbMatrix { us, _ ->
                val a = max(0f, 1f - (us / 1e6f) / 0.15f)
                matrix(1f, floatArrayOf(1f - a, 1f - a, 1f - a), a)
            }
            "Color pop" -> RgbMatrix { us, _ ->
                val boost = 1f + 0.9f * max(0f, 1f - (us / 1e6f) / 0.35f)
                matrix(boost, floatArrayOf(1f, 1f, 1f), 0f)
            }
            "Shake" -> MatrixTransformation { us ->
                val t = us / 1e6
                val decay = max(0.0, 1.0 - t / 0.4)
                Matrix().apply {
                    val z = (1.0 + 0.08 * decay).toFloat()
                    postScale(z, z)
                    postTranslate((sin(t * 90.0) * 0.08 * decay).toFloat(), (cos(t * 77.0) * 0.08 * decay).toFloat())
                }
            }
            else -> null
        }
    }

    private fun zoomEffect(kind: String, dur: Double): Effect = MatrixTransformation { us ->
        val z = zoomScale(kind, us / 1e6, dur).toFloat()
        Matrix().apply { postScale(z, z) }
    }

    private fun colorMatrix(sat: Float, gain: FloatArray, offset: Float): Effect {
        val m = matrix(sat, gain, offset)
        return RgbMatrix { _, _ -> m }
    }

    /** Column-major 4x4: out = gain * (sat * c + (1 - sat) * luma(c)) + offset. */
    private fun matrix(sat: Float, gain: FloatArray, offset: Float): FloatArray {
        val lum = floatArrayOf(0.299f, 0.587f, 0.114f)
        val m = FloatArray(16)
        for (row in 0..2) for (col in 0..2) {
            val v = (if (row == col) sat else 0f) + (1f - sat) * lum[col]
            m[col * 4 + row] = gain[row] * v
        }
        m[12] = offset; m[13] = offset; m[14] = offset
        m[15] = 1f
        return m
    }
}
// END OF FILE
