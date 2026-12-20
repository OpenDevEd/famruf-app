package net.famruf.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Synthetic accelerometer signals at 50 Hz (20 ms per sample), in g. */
class FallDetectorTest {

    private class Signal {
        val samples = mutableListOf<Pair<Long, Double>>()
        var t = 0L
        fun hold(ms: Long, g: (Long) -> Double): Signal {
            val end = t + ms
            while (t < end) { samples += t to g(t); t += 20 }
            return this
        }
        fun level(ms: Long, g: Double) = hold(ms) { g }
        /** Small sensor noise around 1 g. */
        fun rest(ms: Long) = hold(ms) { 1.0 + 0.01 * sin(it / 37.0) }
    }

    /** Stage 3 (stillness) switched on, as before 20 Dec. */
    private fun run(s: Signal): List<FallDetector.Event> = runWith(FallDetector(requireStillness = true), s)

    private fun runWith(d: FallDetector, s: Signal): List<FallDetector.Event> {
        return s.samples.mapNotNull { (t, g) -> d.addG(t, g) }
    }

    private fun falls(events: List<FallDetector.Event>) = events.filterIsInstance<FallDetector.Event.Fall>()

    @Test fun fallThenLyingStill_isAFall() {
        val s = Signal().rest(2000).level(300, 0.2).level(40, 3.5).level(60, 1.8).rest(8000)
        val e = run(s)
        assertEquals("events: $e", 1, falls(e).size)
        val f = falls(e).first()
        assertTrue(f.peakG >= 3.5)
        assertTrue(f.freeFallMs in 280..320)
    }

    @Test fun impactInTheSampleThatEndsFreeFall_isAFall() {
        val s = Signal().rest(1000).level(300, 0.1).level(20, 4.0).rest(8000)
        assertEquals(1, falls(run(s)).size)
    }

    @Test fun droppedAndPickedUp_isNotAFall() {
        val s = Signal().rest(1000).level(300, 0.1).level(40, 4.0).rest(2500)
            .hold(3000) { 1.0 + 0.5 * sin(2 * PI * it / 600.0) }   // picked up, moving
            .rest(5000)
        val e = run(s)
        assertEquals("events: $e", 0, falls(e).size)
        assertTrue(e.any { it is FallDetector.Event.Moved })
    }

    @Test fun walking_isNotAFall() {
        // Walking: about 2 steps a second, 0.7–1.4 g.
        val s = Signal().hold(60_000) { 1.05 + 0.35 * sin(2 * PI * it / 500.0) }
        assertEquals(0, falls(run(s)).size)
    }

    @Test fun shortDipBelowThreshold_isIgnored() {
        val s = Signal().rest(1000).level(60, 0.3).level(40, 3.0).rest(8000)
        assertTrue(run(s).isEmpty())
    }

    @Test fun freeFallWithoutImpact_isNotAFall() {
        val s = Signal().rest(1000).level(300, 0.2).rest(8000)
        val e = run(s)
        assertEquals(0, falls(e).size)
        assertTrue(e.any { it is FallDetector.Event.NoImpact })
    }

    @Test fun sitDownHard_noFreeFall_isNotAFall() {
        val s = Signal().rest(1000).level(200, 0.75).level(60, 2.8).rest(8000)
        assertEquals(0, falls(run(s)).size)
    }

    // Default since 20 Dec: the fall is reported at the impact.

    @Test fun default_reportsFallAtImpact_evenIfMovedAfterwards() {
        val s = Signal().rest(1000).level(300, 0.1).level(40, 4.0)
            .hold(3000) { 1.0 + 0.5 * sin(2 * PI * it / 600.0) }
        val e = runWith(FallDetector(), s)
        assertEquals("events: $e", 1, falls(e).size)
        assertTrue(e.none { it is FallDetector.Event.Moved })
    }

    @Test fun default_walkingAndSittingAreNotFalls() {
        val walk = Signal().hold(60_000) { 1.05 + 0.35 * sin(2 * PI * it / 500.0) }
        assertEquals(0, falls(runWith(FallDetector(), walk)).size)
        val sit = Signal().rest(1000).level(200, 0.75).level(60, 2.8).rest(3000)
        assertEquals(0, falls(runWith(FallDetector(), sit)).size)
    }

    @Test fun detectsAgainAfterAFall() {
        val s = Signal().rest(1000).level(300, 0.2).level(40, 3.5).rest(8000)
            .level(300, 0.2).level(40, 3.5).rest(8000)
        assertEquals(2, falls(run(s)).size)
    }
}
