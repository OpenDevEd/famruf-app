package net.famruf.main

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Decides from accelerometer samples whether the phone is being moved
 * (picked up, carried), as opposed to lying still. Pure logic, no Android.
 *
 * The magnitude of acceleration is compared with its slow running average:
 * lying still it stays within a few hundredths of m/s²; handling the phone
 * changes it by more than [thresholdMs2].
 */
class MovementDetector(private val thresholdMs2: Float = 1.0f, private val alpha: Float = 0.02f) {
    private var avg = Float.NaN

    /** Returns true if this sample shows movement. */
    fun add(x: Float, y: Float, z: Float): Boolean {
        val m = sqrt(x * x + y * y + z * z)
        if (avg.isNaN()) { avg = m; return false }
        val moved = abs(m - avg) > thresholdMs2
        avg += alpha * (m - avg)
        return moved
    }
}
