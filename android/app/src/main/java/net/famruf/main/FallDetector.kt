package net.famruf.main

import kotlin.math.sqrt

/**
 * Detects a likely fall from accelerometer samples: free fall, then an
 * impact, then the phone lying still. Pure Kotlin (no Android types), so it
 * can be tested on the JVM with synthetic signals.
 *
 * All accelerations in g (1 g = 9.81 m/s²), times in milliseconds from the
 * sensor's own timestamps, so batched delivery does not matter.
 *
 * Stages:
 *  1. **Free fall:** magnitude below [freeFallG] for at least [freeFallMinMs].
 *  2. **Impact:** magnitude above [impactG] within [impactWindowMs] after the
 *     free fall ended.
 *  3. **Settle** for [settleMs], then **stillness** for [stillMs]: the
 *     standard deviation of the magnitude stays below [stillSdG] and no
 *     sample deviates from 1 g by more than [stillMaxDevG]. Any larger
 *     movement means the person (or whoever picked the phone up) is moving:
 *     no fall reported.
 *
 * A dropped phone passes all three stages as well; that is why a detected
 * fall always asks the person first (FallCheckActivity).
 *
 * Decided 20 Dec: by default ([requireStillness] = false) the fall
 * is reported **at the impact**; movement afterwards does not cancel it,
 * only the person (slide-up „Mir geht es gut“) can. Stage 3 is kept for
 * comparison and tests.
 */
class FallDetector(
    val freeFallG: Double = 0.6,
    val freeFallMinMs: Long = 100,
    val impactG: Double = 2.5,
    val impactWindowMs: Long = 1000,
    val settleMs: Long = 1500,
    val stillMs: Long = 5000,
    val stillSdG: Double = 0.1,
    val stillMaxDevG: Double = 0.4,
    val requireStillness: Boolean = false,
) {
    /** What happened, for the diagnostic log and for the caller. */
    sealed class Event {
        data class FreeFall(val durationMs: Long, val minG: Double) : Event()
        data class Impact(val peakG: Double) : Event()
        data class Moved(val sdG: Double, val maxDevG: Double) : Event()
        data class NoImpact(val afterMs: Long) : Event()
        data class Fall(val freeFallMs: Long, val minG: Double, val peakG: Double, val sdG: Double) : Event()
    }

    private enum class State { IDLE, FREE_FALL, WAIT_IMPACT, SETTLE, STILL }

    private var state = State.IDLE
    private var ffStart = 0L
    private var ffEnd = 0L
    private var ffMin = 9.0
    private var ffDuration = 0L
    private var impactAt = 0L
    private var peak = 0.0
    private var n = 0
    private var sum = 0.0
    private var sumSq = 0.0
    private var maxDev = 0.0

    fun reset() {
        state = State.IDLE
        ffMin = 9.0
        peak = 0.0
        n = 0; sum = 0.0; sumSq = 0.0; maxDev = 0.0
    }

    /** Feed one sample (m/s² per axis, as Android delivers them). */
    fun addMs2(tMs: Long, x: Float, y: Float, z: Float): Event? =
        addG(tMs, sqrt((x * x + y * y + z * z).toDouble()) / 9.80665)

    /** Feed one sample as a magnitude in g. Returns an event when a stage ends. */
    fun addG(tMs: Long, g: Double): Event? {
        when (state) {
            State.IDLE -> if (g < freeFallG) {
                state = State.FREE_FALL
                ffStart = tMs
                ffMin = g
            }

            State.FREE_FALL -> if (g < freeFallG) {
                if (g < ffMin) ffMin = g
            } else {
                val d = tMs - ffStart
                if (d >= freeFallMinMs) {
                    state = State.WAIT_IMPACT
                    ffEnd = tMs
                    ffDuration = d
                    peak = g
                    // The impact may be this very sample.
                    if (g >= impactG) return startSettle(tMs, g)
                    return Event.FreeFall(d, ffMin)
                } else {
                    reset()
                }
            }

            State.WAIT_IMPACT -> {
                if (g > peak) peak = g
                if (g >= impactG) return startSettle(tMs, g)
                if (tMs - ffEnd > impactWindowMs) {
                    val e = Event.NoImpact(tMs - ffEnd)
                    reset()
                    // This sample may itself begin a new free fall.
                    addG(tMs, g)
                    return e
                }
            }

            State.SETTLE -> {
                if (g > peak) peak = g
                if (tMs - impactAt >= settleMs) {
                    state = State.STILL
                    n = 0; sum = 0.0; sumSq = 0.0; maxDev = 0.0
                    accumulate(g)
                }
            }

            State.STILL -> {
                accumulate(g)
                val sd = sd()
                if (maxDev > stillMaxDevG || (n >= 10 && sd > stillSdG)) {
                    val e = Event.Moved(sd, maxDev)
                    reset()
                    return e
                }
                if (tMs - impactAt >= settleMs + stillMs) {
                    val e = Event.Fall(ffDuration, ffMin, peak, sd)
                    reset()
                    return e
                }
            }
        }
        return null
    }

    private fun startSettle(tMs: Long, g: Double): Event {
        if (!requireStillness) {
            val e = Event.Fall(ffDuration, ffMin, maxOf(peak, g), 0.0)
            reset()
            return e
        }
        state = State.SETTLE
        impactAt = tMs
        if (g > peak) peak = g
        return Event.Impact(g)
    }

    private fun accumulate(g: Double) {
        n++
        sum += g
        sumSq += g * g
        val dev = kotlin.math.abs(g - 1.0)
        if (dev > maxDev) maxDev = dev
    }

    private fun sd(): Double {
        if (n < 2) return 0.0
        val mean = sum / n
        return sqrt((sumSq / n - mean * mean).coerceAtLeast(0.0))
    }
}
