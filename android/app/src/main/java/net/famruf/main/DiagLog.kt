package net.famruf.main

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostic log: logcat (tag "Famruf") plus a small file on the phone, shown
 * on the main screen, so test results can be read without a computer.
 */
object DiagLog {
    private const val TAG = "Famruf"
    private const val MAX_BYTES = 200_000L
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val listeners = mutableListOf<() -> Unit>()

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "diag.log")
    }

    fun i(msg: String) = write("I", msg)
    fun w(msg: String) = write("W", msg)
    fun e(msg: String, t: Throwable? = null) =
        write("E", if (t == null) msg else "$msg: ${t.javaClass.simpleName}: ${t.message}")

    @Synchronized
    private fun write(level: String, msg: String) {
        when (level) {
            "E" -> Log.e(TAG, msg)
            "W" -> Log.w(TAG, msg)
            else -> Log.i(TAG, msg)
        }
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) f.writeText(f.readText().takeLast((MAX_BYTES / 2).toInt()))
            f.appendText("${fmt.format(Date())} $level $msg\n")
        }
        listeners.toList().forEach { it() }
    }

    fun tail(lines: Int = 80): String =
        runCatching { file?.readLines()?.takeLast(lines)?.reversed()?.joinToString("\n") }
            .getOrNull() ?: ""

    @Synchronized fun clear() { file?.writeText("") ; listeners.toList().forEach { it() } }
    @Synchronized fun addListener(l: () -> Unit) { listeners += l }
    @Synchronized fun removeListener(l: () -> Unit) { listeners -= l }
}
