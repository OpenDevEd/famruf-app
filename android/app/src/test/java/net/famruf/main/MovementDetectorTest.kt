package net.famruf.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovementDetectorTest {
    private val g = 9.81f

    @Test fun lyingStillIsNotMovement() {
        val d = MovementDetector()
        var any = false
        repeat(500) { i -> any = any or d.add(0.01f * (i % 3), 0.02f, g + 0.03f * (i % 2)) }
        assertFalse(any)
    }

    @Test fun pickingUpIsMovement() {
        val d = MovementDetector()
        repeat(100) { d.add(0f, 0f, g) }
        assertTrue(d.add(2.5f, 1.0f, g + 2.0f))
    }

    @Test fun tiltingSlowlyIsNotMovement() {
        // Same magnitude, different direction: turning the phone over slowly on a table.
        val d = MovementDetector()
        var any = false
        for (i in 0..200) {
            val a = i / 200.0 * Math.PI / 2
            any = any or d.add((g * Math.sin(a)).toFloat(), 0f, (g * Math.cos(a)).toFloat())
        }
        assertFalse(any)
    }
}
