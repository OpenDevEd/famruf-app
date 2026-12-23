package net.famruf.main

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.text.format.DateUtils

/**
 * Status of the Omatelefon, asked for by a family phone („Nach Updates
 * suchen“): app version, battery, fall detection. The Omatelefon answers on
 * the family topic; every family phone stores and shows the last answer.
 */
object PhoneStatus {
    private const val PREFS = "famruf"
    private const val KEY = "oma_status"
    private const val KEY_AT = "oma_status_at"
    private const val KEY_FIELDS = "oma_status_fields"

    /** Family phone: the fields of the last report, for the traffic light; null if none. */
    fun fields(ctx: Context): Map<String, String>? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FIELDS, null)
            ?.let { runCatching { SealedStatus.decode(it) }.getOrNull() }

    /** Omatelefon: what it reports about itself. */
    fun own(ctx: Context): Map<String, String> {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val fall = when {
            !Config.fallDetection(ctx) -> "aus"
            FallService.running -> "an"
            else -> "an (läuft nicht!)"
        }
        return Activities.fields(ctx) + mapOf(
            "type" to "status",
            "versionName" to BuildConfig.VERSION_NAME,
            "versionCode" to BuildConfig.VERSION_CODE.toString(),
            "battery" to battery.toString(),
            "charging" to if (bm.isCharging) "1" else "0",
            "fall" to fall,
            "model" to Build.MODEL,
            "name" to Config.name(ctx),
            "moved" to Movement.lastMoved(ctx).toString(),
            "update" to (Updater.state(ctx) ?: ""),
        )
    }

    /** Family phone: an answer arrived. */
    fun store(ctx: Context, data: Map<String, String>) {
        val line = buildString {
            append(data["name"]?.takeIf { it.isNotBlank() } ?: "Omatelefon")
            append(": Version ${data["versionName"]}")
            append(" · Akku ${data["battery"]} %")
            if (data["charging"] == "1") append(" (lädt)")
            append(" · Sturzerkennung ${data["fall"]}")
            append(" · ${data["model"]}")
            data["moved"]?.toLongOrNull()?.let { append("\n" + Locator.movedLine(it, data["fall"])) }
            Activities.line(data)?.let { append("\n$it") }
            data["update"]?.takeIf { it.isNotBlank() }?.let { append("\nAuf dem Omatelefon: $it") }
        }
        // Time of sending if given (a delayed message is old news), never in the future.
        val now = System.currentTimeMillis()
        val at = data["sent"]?.toLongOrNull()?.coerceAtMost(now) ?: now
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, line).putLong(KEY_AT, at).putString(KEY_FIELDS, SealedStatus.encode(data)).apply()
        DiagLog.i("Omatelefon status: ${data["versionName"]}, battery ${data["battery"]} %, fall ${data["fall"]}")
    }

    /** Family phone: the line to show, with its age. */
    fun shown(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val line = p.getString(KEY, null) ?: return "Omatelefon: noch keine Antwort (\u201eNach Updates suchen\u201c fragt es an)"
        val at = p.getLong(KEY_AT, 0)
        val age = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        return (if (CheckIn.isStale(ctx)) "⚠ Meldet sich nicht! " else "") +
            "$line\nStand dieser Angaben: $age (" +
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at)) +
            "). Das Omatelefon meldet sich alle ${CheckIn.PERIOD_MIN} min."
    }

    /** Family phone: when the last report was sent; 0 if none yet. */
    fun lastAt(ctx: Context): Long = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_AT, 0)
}
