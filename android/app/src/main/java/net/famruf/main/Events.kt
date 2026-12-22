package net.famruf.main

import android.content.Context
import java.text.DateFormat
import java.util.Date

/**
 * Events from the Omatelefon to the family phones (0.0.26): anything that
 * went wrong or needs a person (update refused, update waiting for a tap,
 * download failed) and a few notices (update installed). The Omatelefon
 * never keeps such things to itself.
 *
 * Sealed like the check-ins. If sending fails (no network), the event waits
 * and goes out with the next check-in. Family phones notify, write it to
 * their log and keep the last [KEEP] for the main screen.
 */
object Events {
    private const val PREFS = "famruf"
    private const val KEY_PENDING = "events_pending"
    private const val KEY_RECENT = "events_recent"
    private const val KEY_LAST_VERSION = "last_version_code"
    private const val KEEP = 20

    // --- Omatelefon ---

    /** Report an event. Returns at once; sends in the background. */
    fun report(ctx: Context, kind: String, text: String, detail: String = "", problem: Boolean = true) {
        if (Config.role(ctx) != Config.Role.CALLEE) return
        DiagLog.w("Event to the family: $kind: $text ${detail.take(200)}")
        val fields = mapOf(
            "kind" to kind, "text" to text, "detail" to detail.take(300),
            "problem" to if (problem) "1" else "0",
            "at" to System.currentTimeMillis().toString(),
            "versionName" to BuildConfig.VERSION_NAME,
            "name" to Config.name(ctx),
        )
        synchronized(this) {
            val p = prefs(ctx)
            val queue = p.getString(KEY_PENDING, "")!!.lines().filter { it.isNotBlank() } + SealedStatus.encode(fields)
            p.edit().putString(KEY_PENDING, queue.takeLast(KEEP).joinToString("\n")).apply()
        }
        Thread { flush(ctx) }.start()
    }

    /** Send waiting events. Blocking (network); never throws. Also called by every check-in. */
    fun flush(ctx: Context) {
        if (Config.role(ctx) != Config.Role.CALLEE || !Config.fcmSendConfigured) return
        synchronized(this) {
            val p = prefs(ctx)
            val queue = p.getString(KEY_PENDING, "")!!.lines().filter { it.isNotBlank() }.toMutableList()
            while (queue.isNotEmpty()) {
                val fields = runCatching { SealedStatus.decode(queue.first()) }.getOrNull()
                if (fields != null) {
                    val data = CheckIn.key?.let { mapOf("type" to "event", "sealed" to SealedStatus.seal(fields, it)) }
                        ?: (fields + ("type" to "event"))
                    val ok = runCatching { FcmSender.send(Config.alarmTopic(ctx), data, ttlSeconds = 24 * 3600) }
                        .onFailure { DiagLog.w("Event not sent yet (next check-in tries again): ${it.message}") }
                        .isSuccess
                    if (!ok) break
                }
                queue.removeAt(0)
                p.edit().putString(KEY_PENDING, queue.joinToString("\n")).apply()
            }
        }
    }

    /** At app start: report a version change (the update went through). */
    fun checkVersion(ctx: Context) {
        val p = prefs(ctx)
        val last = p.getInt(KEY_LAST_VERSION, 0)
        if (last == BuildConfig.VERSION_CODE) return
        p.edit().putInt(KEY_LAST_VERSION, BuildConfig.VERSION_CODE).apply()
        if (last != 0) report(ctx, "updated", "Update auf ${BuildConfig.VERSION_NAME} installiert", problem = false)
    }

    // --- Family phone ---

    fun received(ctx: Context, data: Map<String, String>) {
        val f = data["sealed"]?.let { s ->
            val k = CheckIn.key ?: run { DiagLog.w("Sealed event, but this build has no key"); return }
            SealedStatus.open(s, k) ?: run { DiagLog.w("Event could not be opened"); return }
        } ?: data
        val who = f["name"]?.takeIf { it.isNotBlank() } ?: "Omatelefon"
        val problem = f["problem"] == "1"
        val text = f["text"] ?: f["kind"] ?: "?"
        val at = f["at"]?.toLongOrNull() ?: System.currentTimeMillis()
        val detail = f["detail"]?.takeIf { it.isNotBlank() }
        val line = "$who: $text" + (detail?.let { " ($it)" } ?: "")
        if (problem) DiagLog.w(line) else DiagLog.i(line)
        remember(ctx, at, "$who: $text")
        CheckIn.notify(ctx, 0x3300 + (f["kind"].hashCode() and 0xff), "$who: $text",
            "${time(at)}, Version ${f["versionName"]}" + (detail?.let { "\n$it" } ?: ""), loud = problem)
    }

    /** Keep an event for the main screen (also used for crash reports). */
    fun remember(ctx: Context, at: Long, text: String) {
        synchronized(this) {
            val p = prefs(ctx)
            val list = p.getString(KEY_RECENT, "")!!.lines().filter { it.isNotBlank() } + "$at\t$text"
            p.edit().putString(KEY_RECENT, list.takeLast(KEEP).joinToString("\n")).apply()
        }
    }

    /** „Letzte Ereignisse“ for the main screen, newest first; empty if none. */
    fun recent(ctx: Context, n: Int = 3): String {
        val lines = prefs(ctx).getString(KEY_RECENT, "")!!.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""
        return "Letzte Ereignisse:\n" + lines.takeLast(n).reversed().joinToString("\n") { l ->
            val at = l.substringBefore('\t').toLongOrNull() ?: 0
            "· ${time(at)} ${l.substringAfter('\t')}"
        }
    }

    private fun time(at: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
