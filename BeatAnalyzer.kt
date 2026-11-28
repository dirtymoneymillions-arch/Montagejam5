package com.beateditor

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Finds the beats of a song with the phone's hardware audio decoder (no librosa needed). */
object BeatAnalyzer {
    private const val HOPS_PER_SEC = 100

    fun analyze(context: Context, uri: Uri, maxSeconds: Int = 240): Song {
        val env = loudnessEnvelope(context, uri, maxSeconds)
        require(env.size > 8 * HOPS_PER_SEC) { "Song is too short to find beats" }
        return trackBeats(env)
    }

    /** RMS loudness every 10 ms. Decodes on the hardware codec, mixes down to mono on the fly. */
    private fun loudnessEnvelope(context: Context, uri: Uri, maxSeconds: Int): FloatArray {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
        }
        require(track >= 0 && fmt != null) { "No audio track found" }
        ex.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()

        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var hop = max(1, sr / HOPS_PER_SEC)
        val env = ArrayList<Float>(maxSeconds * HOPS_PER_SEC)
        var acc = 0.0
        var cnt = 0
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || ex.sampleTime > maxSeconds * 1_000_000L) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val out = codec.getOutputBuffer(oi)!!
                    out.position(info.offset)
                    out.limit(info.offset + info.size)
                    val sb = out.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val frames = sb.remaining() / max(1, ch)
                    for (f in 0 until frames) {
                        var m = 0f
                        for (c in 0 until ch) m += sb.get()
                        m /= (ch * 32768f)
                        acc += (m * m).toDouble()
                        if (++cnt >= hop) {
                            env.add(sqrt(acc / cnt).toFloat())
                            acc = 0.0; cnt = 0
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    hop = max(1, sr / HOPS_PER_SEC)
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
        return env.toFloatArray()
    }

    /** Tempo from autocorrelation of the loudness jumps, then the best beat phase. */
    fun trackBeats(env: FloatArray): Song {
        val n = env.size
        val flux = FloatArray(n)
        for (i in 1 until n) flux[i] = max(0f, ln(1f + 100f * env[i]) - ln(1f + 100f * env[i - 1]))

        val minLag = 33   // 180 BPM
        val maxLag = 86   // 70 BPM
        var bestLag = 50
        var bestScore = -1.0
        for (lag in minLag..maxLag) {
            var s = 0.0
            for (i in 0 until n - lag) s += flux[i] * flux[i + lag]
            s /= (n - lag)
            val z = ln(lag / 50.0) / 0.6
            s *= exp(-0.5 * z * z)                       // prefer musical tempos around 120 BPM
            if (s > bestScore) { bestScore = s; bestLag = lag }
        }
        var bestPhase = 0
        var bestSum = -1.0
        for (p in 0 until bestLag) {
            var s = 0.0
            var i = p
            while (i < n) { s += flux[i]; i += bestLag }
            if (s > bestSum) { bestSum = s; bestPhase = p }
        }
        val beats = ArrayList<Double>()
        var pos = bestPhase
        while (pos < n) { beats.add(pos / HOPS_PER_SEC.toDouble()); pos += bestLag }

        val sorted = env.sortedArray()
        val ref = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)] + 1e-9f
        val half = bestLag / 2
        val energy = DoubleArray(beats.size) { b ->
            val c = (beats[b] * HOPS_PER_SEC).toInt()
            val a = max(0, c - half)
            val z = min(n, c + half + 1)
            var s = 0.0
            for (i in a until z) s += env[i]
            min(1.0, (s / max(1, z - a)) / ref)
        }
        return Song(beats.toDoubleArray(), energy)
    }
}
