package net.famruf.main

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.DateFormat
import java.util.Date

/**
 * Crash recorder (0.0.20).
 *
 * When the app crashes, the stack trace is written to a file before the
 * process ends. At the next start the main screen shows it once („Famruf ist
 * abgestürzt“, with a copy button). The Omatelefon also tells the family
 * phones, at the next start or check-in: a crash there may mean fall
 * detection or calls are not working.
 *
 * Only the trace, version and time are kept: no content, no personal data.
 */
object CrashReporter {
    private const val FILE = "last-crash.txt"
    private const val PREFS = "famruf"
    private const val KEY_SHOWN = "crash_shown"
    private const val KEY_REPORTED = "crash_reported"
    private const val MAX_TRACE = 8000

    class Crash(val at: Long, val version: String, val thread: String, val trace: String) {
        /** First line: exception and message. */
        val summary: String get() = trace.lineSequence().firstOrNull()?.trim()?.take(200) ?: "?"

        /** The first frame in our own code, if any. */
        val where: String get() = trace.lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith("at net.famruf.") }?.removePrefix("at ")?.take(150) ?: ""

        val time: String get() =
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))
    }

    /** From Application.onCreate: record crashes; report an earlier one. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { record(app, thread, e) }
            previous?.uncaughtException(thread, e)
        }
        if (pendingReport(app) != null) {
            Thread {
                Thread.sleep(3000)
                reportPending(app)
            }.start()
        }
    }

    private fun record(ctx: Context, thread: Thread, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val now = System.currentTimeMillis()
        File(ctx.filesDir, FILE).writeText(
            "$now\n${BuildConfig.VERSION_NAME}\n${thread.name}\n${sw.toString().take(MAX_TRACE)}")
        // commit(), not apply(): the process is about to end.
        prefs(ctx).edit().putBoolean(KEY_SHOWN, false).putBoolean(KEY_REPORTED, false).commit()
        val c = last(ctx)
        DiagLog.e("CRASH in ${thread.name}: ${c?.summary} ${c?.where}")
    }

    fun last(ctx: Context): Crash? = runCatching {
        val lines = File(ctx.filesDir, FILE).takeIf { it.exists() }?.readLines() ?: return null
        if (lines.size < 4) return null
        Crash(lines[0].toLong(), lines[1], lines[2], lines.drop(3).joinToString("\n"))
    }.getOrNull()

    /** A crash not yet shown on this phone's screen. */
    fun unshown(ctx: Context): Crash? =
        if (prefs(ctx).getBoolean(KEY_SHOWN, true)) null else last(ctx)

    fun markShown(ctx: Context) = prefs(ctx).edit().putBoolean(KEY_SHOWN, true).apply()

    private fun pendingReport(ctx: Context): Crash? =
        if (prefs(ctx).getBoolean(KEY_REPORTED, true)) null else last(ctx)

    /** Omatelefon: tell the family phones about a crash. Blocking (network); never throws. */
    fun reportPending(ctx: Context) {
        runCatching {
            if (Config.role(ctx) != Config.Role.CALLEE || !Config.fcmSendConfigured) return
            val c = pendingReport(ctx) ?: return
            val fields = mapOf(
                "type" to "crash",
                "at" to c.at.toString(),
                "versionName" to c.version,
                "summary" to c.summary,
                "where" to c.where,
                "name" to Config.name(ctx),
            )
            val key = CheckIn.key
            val data = key?.let { mapOf("type" to "crash", "sealed" to SealedStatus.seal(fields, it)) } ?: fields
            FcmSender.send(Config.alarmTopic(ctx), data, ttlSeconds = 24 * 3600)
            prefs(ctx).edit().putBoolean(KEY_REPORTED, true).apply()
            DiagLog.i("Crash reported to the family phones")
        }.onFailure { DiagLog.e("Crash report failed (retried at the next check-in)", it) }
    }

    /** Family phone: the Omatelefon reported a crash. */
    fun received(ctx: Context, data: Map<String, String>) {
        val f = data["sealed"]?.let { s ->
            val k = CheckIn.key ?: run { DiagLog.w("Sealed crash report, but this build has no key"); return }
            SealedStatus.open(s, k) ?: run { DiagLog.w("Crash report could not be opened"); return }
        } ?: data
        val at = f["at"]?.toLongOrNull()?.let {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
        } ?: "?"
        val who = f["name"]?.takeIf { it.isNotBlank() } ?: "Omatelefon"
        DiagLog.w("$who crashed at $at (${f["versionName"]}): ${f["summary"]} ${f["where"]}")
        Events.remember(ctx, f["at"]?.toLongOrNull() ?: System.currentTimeMillis(), "$who: App abgestürzt")
        CheckIn.notify(ctx, 0x3100, "$who: App abgestürzt",
            "$at, Version ${f["versionName"]}.\n${f["summary"]}\n${f["where"]}\n" +
                "Die App sollte neu gestartet sein; bitte prüfen, ob sie läuft.", loud = true)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
