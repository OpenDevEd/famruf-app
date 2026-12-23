package net.famruf.main

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.text.format.DateUtils
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The family phones in the network (0.0.28). Each family phone reports
 * itself, sealed, to the family topic: on start, when „Nach Updates
 * suchen“ asks, and every [PERIOD_MIN] minutes. Every family phone keeps
 * the latest report of each other one (keyed by a random id per install)
 * and lists them under the Omatelefon's status. Only the latest state is
 * kept; phones not heard from for [FORGET_DAYS] days are dropped.
 */
object Members {
    const val PERIOD_MIN = 60L
    private const val FORGET_DAYS = 30L
    private const val PREFS = "famruf"
    private const val KEY = "members"
    private const val KEY_LAST_SENT = "member_last_sent"

    /** This phone's own report. */
    fun own(ctx: Context): Map<String, String> {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        return mapOf(
            "id" to Config.deviceId(ctx),
            "name" to Config.name(ctx),
            "model" to Build.MODEL,
            "versionName" to BuildConfig.VERSION_NAME,
            "versionCode" to BuildConfig.VERSION_CODE.toString(),
            "battery" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).toString(),
            "charging" to if (bm.isCharging) "1" else "0",
            "update" to (Updater.state(ctx) ?: ""),
        )
    }

    /** Blocking (network). Family phones only. */
    fun send(ctx: Context, reason: String) {
        if (Config.role(ctx) != Config.Role.CALLER || !Config.fcmSendConfigured) return
        val k = CheckIn.key ?: run { DiagLog.w("No key: family phone not reported"); return }
        val now = System.currentTimeMillis()
        val fields = own(ctx) + mapOf("reason" to reason, "sent" to now.toString())
        FcmSender.send(Config.alarmTopic(ctx), mapOf("type" to "member", "sealed" to SealedStatus.seal(fields, k)),
            ttlSeconds = (PERIOD_MIN * 60).toInt())
        prefs(ctx).edit().putLong(KEY_LAST_SENT, now).apply()
        DiagLog.i("Family phone reported to the others ($reason)")
    }

    fun sendIfDue(ctx: Context) {
        val last = prefs(ctx).getLong(KEY_LAST_SENT, 0)
        if (System.currentTimeMillis() - last >= TimeUnit.MINUTES.toMillis(PERIOD_MIN - 1)) send(ctx, "periodic")
    }

    fun received(ctx: Context, data: Map<String, String>) {
        val k = CheckIn.key ?: return
        val f = data["sealed"]?.let { SealedStatus.open(it, k) } ?: run { DiagLog.w("Family report could not be opened"); return }
        val id = f["id"] ?: return
        if (id == Config.deviceId(ctx)) return // our own report, back from the topic
        val now = System.currentTimeMillis()
        val at = f["sent"]?.toLongOrNull()?.coerceAtMost(now) ?: now
        val all = load(ctx)
        all.put(id, JSONObject(f + ("at" to at.toString())))
        save(ctx, all)
        DiagLog.i("Family phone ${f["name"]?.ifBlank { null } ?: f["model"]}: ${f["versionName"]}, battery ${f["battery"]} %")
    }

    /** The list for a family phone's screen: this phone first, then the others, newest first. */
    fun shown(ctx: Context): String {
        val now = System.currentTimeMillis()
        val lines = mutableListOf("Familie-Telefone:", "· " + line(own(ctx), self = true, at = now, now = now))
        val all = load(ctx)
        val others = all.keys().asSequence().mapNotNull { id ->
            all.optJSONObject(id)?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
        }.sortedByDescending { it["at"]?.toLongOrNull() ?: 0 }.toList()
        others.forEach { lines += "· " + line(it, self = false, at = it["at"]?.toLongOrNull() ?: 0, now = now) }
        if (others.isEmpty()) lines += "· (noch keine anderen gemeldet)"
        return lines.joinToString("\n")
    }

    private fun line(f: Map<String, String>, self: Boolean, at: Long, now: Long): String = buildString {
        val name = f["name"]?.takeIf { it.isNotBlank() }
        append(if (self) "Dieses Telefon" + (name?.let { " ($it)" } ?: "") else name ?: "Ohne Namen")
        append(" · ${f["model"]} · Version ${f["versionName"]} · Akku ${f["battery"]} %")
        if (f["charging"] == "1") append(" (lädt)")
        if (!self) append(" · gemeldet " + DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS) +
            " (" + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at)) + ")")
        f["update"]?.takeIf { it.isNotBlank() }?.let { append("\n   Update: $it") }
    }

    private fun load(ctx: Context): JSONObject {
        val o = prefs(ctx).getString(KEY, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(FORGET_DAYS)
        o.keys().asSequence().toList().forEach { id ->
            if ((o.optJSONObject(id)?.optString("at")?.toLongOrNull() ?: 0) < cutoff) o.remove(id)
        }
        return o
    }

    private fun save(ctx: Context, o: JSONObject) = prefs(ctx).edit().putString(KEY, o.toString()).apply()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
