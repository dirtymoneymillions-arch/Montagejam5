package com.beateditor

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

const val MIN_LEN = 0.1

val EFFECTS = listOf(
    "None", "White flash", "Black and white", "Zoom in", "Zoom out",
    "Zoom punch", "Shake", "Color pop"
)
val AURA_EFFECTS = listOf("Zoom in", "Zoom punch", "Shake")

/** One piece of the edit: a slice of a source video. Immutable, so UI state is simple. */
data class Segment(
    val srcStart: Double,
    val srcEnd: Double,
    val effect: String = "None",
    val speed: Double = 1.0,
    val speedEnd: Double? = null,   // set = speed ramp from speed to speedEnd
    val src: Int = 0                // index of the imported video
) {
    val sourceLength get() = srcEnd - srcStart
    val avgSpeed get() = if (speedEnd == null) speed else (speed + speedEnd) / 2.0
    val duration get() = sourceLength / avgSpeed

    fun speedAt(t: Double): Double =
        if (speedEnd == null) speed else speed + (speedEnd - speed) * (t / duration)

    fun sourceOffset(t: Double): Double =
        if (speedEnd == null) speed * t
        else speed * t + (speedEnd - speed) * t * t / (2.0 * duration)

    /** Playback speed at a position (seconds) inside the source slice. Used by the exporter. */
    fun speedAtSource(x: Double): Double {
        if (speedEnd == null) return speed
        val d = duration
        val a = (speedEnd - speed) / (2.0 * d)
        val t = if (kotlin.math.abs(a) < 1e-9) x / speed
        else (-speed + sqrt(max(0.0, speed * speed + 4.0 * a * x))) / (2.0 * a)
        return speedAt(t.coerceIn(0.0, d))
    }
}

fun List<Segment>.total() = sumOf { it.duration }

/** Split clip [index] at [off] timeline-seconds into it. Returns null if too close to an edge. */
fun List<Segment>.splitAt(index: Int, off: Double): List<Segment>? {
    val s = getOrNull(index) ?: return null
    if (off < 0.05 || s.duration - off < 0.05) return null
    val cut = s.srcStart + s.sourceOffset(off)
    val (l, r) = if (s.speedEnd == null) {
        s.copy(srcEnd = cut) to s.copy(srcStart = cut)
    } else {
        val mid = s.speedAt(off)
        s.copy(srcEnd = cut, speedEnd = mid) to s.copy(srcStart = cut, speed = mid)
    }
    return take(index) + l + r + drop(index + 1)
}

fun List<Segment>.move(index: Int, delta: Int): List<Segment> {
    val to = index + delta
    if (index !in indices || to !in indices) return this
    val m = toMutableList()
    m.add(to, m.removeAt(index))
    return m
}

// ---------------------------------------------------------------------------
// Beat-driven planning (ported from plan_cuts)
// ---------------------------------------------------------------------------
class Song(val beats: DoubleArray, val energy: DoubleArray)

data class Cut(val start: Double, val end: Double, val fx: Double, val speed: Double, val speedEnd: Double?)

fun planCuts(beats: DoubleArray, energy: DoubleArray, introSeconds: Double,
             aura: Boolean, rnd: Random): List<Cut> {
    val plan = ArrayList<Cut>()
    if (beats.size < 2) return plan
    val first = beats[0]
    var i = 0
    while (i < beats.size - 1) {
        val e = energy[i]
        val inIntro = (beats[i] - first) < introSeconds
        val r = rnd.nextDouble()
        val n: Int
        val fx: Double
        val sp: Pair<Double, Double?>
        if (inIntro || e < 0.30) {
            n = 4; fx = 0.0
            sp = if (aura) {
                when { r < 0.55 -> 0.5 to null; r < 0.75 -> 0.5 to 1.5; else -> 1.0 to null }
            } else {
                when { r < 0.25 -> 0.5 to 1.5; r < 0.55 -> 0.5 to null; else -> 1.0 to null }
            }
        } else if (e < 0.60) {
            n = 2; fx = 0.25
            sp = if (aura) {
                if (r < 0.35) 0.6 to null else 1.0 to null
            } else {
                when { r < 0.20 -> 0.6 to 2.0; r < 0.45 -> 1.5 to null; else -> 1.0 to null }
            }
        } else {
            n = 1; fx = 0.65
            sp = if (aura) {
                if (r < 0.35) 0.5 to null else 1.0 to null
            } else {
                if (r < 0.45) 2.0 to null else 1.0 to null
            }
        }
        val j = min(i + n, beats.size - 1)
        plan.add(Cut(beats[i], beats[j], fx, sp.first, sp.second))
        i = j
    }
    return plan
}

/** Fill a timeline from the beat plan. Cuts land on beats; clips are random slices of the videos. */
fun autoMontage(durations: List<Double>, song: Song, limit: Double,
                useSpeed: Boolean, aura: Boolean, rnd: Random = Random.Default): List<Segment> {
    val effects = if (aura) AURA_EFFECTS else EFFECTS.filter { it != "None" }
    val plan = planCuts(song.beats, song.energy, 8.0, aura, rnd)
    val out = ArrayList<Segment>()
    var total = 0.0
    for (c in plan) {
        val length = c.end - c.start
        if (length <= 0.0) continue
        if (limit > 0 && total + length > limit) break
        var sp = c.speed
        var se = c.speedEnd
        if (!useSpeed) { sp = 1.0; se = null }
        val avg = if (se == null) sp else (sp + se) / 2.0
        val srcLen = length * avg
        val ok = durations.indices.filter { durations[it] > srcLen + 0.05 }
        if (ok.isEmpty()) continue
        val vi = ok.random(rnd)
        val start = rnd.nextDouble() * (durations[vi] - srcLen)
        val fx = if (rnd.nextDouble() < c.fx) effects.random(rnd) else "None"
        out.add(Segment(start, start + srcLen, fx, sp, se, vi))
        total += length
    }
    return out
}

// ---------------------------------------------------------------------------
// Sound, zoom
// ---------------------------------------------------------------------------
const val MODE_SONG = "Song only"
const val MODE_BOTH = "Both"

/** Volume of the clip's own sound. Sped-up or slowed clips are always muted. */
fun origGain(s: Segment, mode: String, origVol: Float, hasSong: Boolean): Float {
    if (!hasSong) return 1f
    val changed = kotlin.math.abs(s.speed - 1.0) > 1e-6 || s.speedEnd != null
    return if (mode == MODE_BOTH && !changed) origVol else 0f
}

fun zoomScale(kind: String, t: Double, dur: Double, amount: Double = 0.35): Double {
    var p = if (dur > 0) (t / dur).coerceIn(0.0, 1.0) else 1.0
    p = p * p * (3.0 - 2.0 * p)
    return when (kind) {
        "Zoom in" -> 1.0 + amount * p
        "Zoom out" -> 1.0 + amount * (1.0 - p)
        "Zoom punch" -> 1.0 + 0.25 * max(0.0, 1.0 - t / 0.2)
        "push" -> 1.0 + 0.10 * p
        else -> 1.0
    }
}
