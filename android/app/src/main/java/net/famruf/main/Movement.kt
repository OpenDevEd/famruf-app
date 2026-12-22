package net.famruf.main

import android.content.Context

/**
 * When the Omatelefon was last moved: a state, not a trace (only the latest
 * time is kept). Fed by the fall-detection service's accelerometer stream,
 * so it is known only while fall detection runs.
 */
object Movement {
    private const val PREFS = "famruf"
    private const val KEY = "last_moved"
    private const val SAVE_EVERY_MS = 60_000L
    private val detector = MovementDetector()
    @Volatile private var lastMoved = 0L
    private var saved = 0L

    /** From the sensor thread, every sample. */
    fun sample(ctx: Context, x: Float, y: Float, z: Float) {
        if (!detector.add(x, y, z)) return
        val now = System.currentTimeMillis()
        lastMoved = now
        if (now - saved >= SAVE_EVERY_MS) {
            saved = now
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, now).apply()
        }
    }

    /** Last movement (ms), 0 if unknown. */
    fun lastMoved(ctx: Context): Long =
        maxOf(lastMoved, ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY, 0))
}
