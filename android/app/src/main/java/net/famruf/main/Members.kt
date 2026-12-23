package net.famruf.main

import android.content.Context
import android.os.Build
import android.text.format.DateUtils
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The family phones in the network (0.0.28). Each family phone reports
 * itself, sealed, to the family topic: once a day, after an update, and
 * when a family phone taps „Nach Updates suchen“; version only, no battery
 * (decided 23 Dec). The daily report is so that a phone on which Famruf
 * was uninstalled or disabled by accident is noticed: after [SILENT_H]
 * hours without a report the others mark it and notify once. Every family
 * phone keeps
 * the latest report of each other one (keyed by a random id per install)
 * and lists them under the Omatelefon's status. Only the latest state is
 * kept; phones not heard from for [FORGET_DAYS] days are dropped.
 */
object Members {
    private const val TTL_S = 24 * 3600
    private const val FORGET_DAYS = 30L
    private const val PREFS = "famruf"
    private const val KEY = "members"
    private const val KEY_REPORTED_VC = "member_reported_vc"
    private const val KEY_LAST_SENT = "member_last_sent"
    const val SILENT_H = 48L

    /** This phone's own report. */
    fun own(ctx: Context): Map<String, String> =
        mapOf(
            "id" to Config.deviceId(ctx),
            "name" to Config.name(ctx),
            "model" to Build.MODEL,
            "versionName" to BuildConfig.VERSION_NAME,
            "versionCode" to BuildConfig.VERSION_CODE.toString(),
            "update" to (Updater.state(ctx) ?: ""),
        )

    /** Blocking (network). Family phones only. */
    fun send(ctx: Context, reason: String) {
        if (Config.role(ctx) != Config.Role.CALLER || !Config.fcmSendConfigured) return
        val k = CheckIn.key ?: run { DiagLog.w("No key: family phone not reported"); return }
        val now = System.currentTimeMillis()
        val fields = own(ctx) + mapOf("reason" to reason, "sent" to now.toString())
        FcmSender.send(Config.alarmTopic(ctx), mapOf("type" to "member", "sealed" to SealedStatus.seal(fields, k)),
            ttlSeconds = TTL_S)
        prefs(ctx).edit().putInt(KEY_REPORTED_VC, BuildConfig.VERSION_CODE).putLong(KEY_LAST_SENT, now).apply()
        DiagLog.i("Family phone reported to the others ($reason)")
    }

    /** After an update (or the first start): report the new version once. Retried at the next start if offline. */
    fun sendIfNewVersion(ctx: Context) {
        if (prefs(ctx).getInt(KEY_REPORTED_VC, 0) != BuildConfig.VERSION_CODE) send(ctx, "update")
    }

    /** Daily (from the check-in watcher), and after an update. */
    fun sendIfDue(ctx: Context) {
        val last = prefs(ctx).getLong(KEY_LAST_SENT, 0)
        if (prefs(ctx).getInt(KEY_REPORTED_VC, 0) != BuildConfig.VERSION_CODE) send(ctx, "update")
        else if (System.currentTimeMillis() - last >= TimeUnit.HOURS.toMillis(23)) send(ctx, "daily")
    }

    /** From the watcher: notify once for each family phone that went silent; once when it is back. */
    fun checkSilent(ctx: Context) {
        val all = load(ctx)
        val now = System.currentTimeMillis()
        var changed = false
        for (id in all.keys().asSequence().toList()) {
            val o = all.optJSONObject(id) ?: continue
            val at = o.optString("at").toLongOrNull() ?: continue
            val silent = now - at >= TimeUnit.HOURS.toMillis(SILENT_H)
            if (silent == (o.optString("warned") == "1")) continue
            o.put("warned", if (silent) "1" else "0")
            changed = true
            val who = o.optString("name").ifBlank { o.optString("model") }
            val text = if (silent) "Famruf auf diesem Telefon meldet sich seit ${(now - at) / 3_600_000} Std. nicht. " +
                "Ist die App noch installiert und nicht abgeschaltet?" else "Meldet sich wieder."
            DiagLog.w("Family phone $who ${if (silent) "silent" else "back"}")
            CheckIn.notify(ctx, 0x3500 + (id.hashCode() and 0xff), "Familie-Telefon $who", text, loud = silent)
        }
        if (changed) save(ctx, all)
    }

    fun received(ctx: Context, data: Map<String, String>) {
        val k = CheckIn.key ?: return
        val f = data["sealed"]?.let { SealedStatus.open(it, k) } ?: run { DiagLog.w("Family report could not be opened"); return }
        val id = f["id"] ?: return
        if (id == Config.deviceId(ctx)) return // our own report, back from the topic
        val now = System.currentTimeMillis()
        val at = f["sent"]?.toLongOrNull()?.coerceAtMost(now) ?: now
        val all = load(ctx)
        val wasWarned = all.optJSONObject(id)?.optString("warned") == "1"
        all.put(id, JSONObject(f + ("at" to at.toString()) + ("warned" to if (wasWarned) "1" else "0")))
        save(ctx, all)
        DiagLog.i("Family phone ${f["name"]?.ifBlank { null } ?: f["model"]}: ${f["versionName"]}")
    }

    /** The list for a family phone's screen: this phone first, then the others, newest first. */
    fun shown(ctx: Context): String {
        val now = System.currentTimeMillis()
        val lines = mutableListOf("Familie-Telefone:", "· " + line(own(ctx), self = true, at = now, now = now))
        val all = load(ctx)
        val others = all.keys().asSequence().mapNotNull { id ->
            all.optJSONObject(id)?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } - "warned" }
        }.sortedByDescending { it["at"]?.toLongOrNull() ?: 0 }.toList()
        others.forEach { lines += "· " + line(it, self = false, at = it["at"]?.toLongOrNull() ?: 0, now = now) }
        if (others.isEmpty()) lines += "· (noch keine anderen gemeldet)"
        return lines.joinToString("\n")
    }

    private fun line(f: Map<String, String>, self: Boolean, at: Long, now: Long): String = buildString {
        val name = f["name"]?.takeIf { it.isNotBlank() }
        append(if (self) "Dieses Telefon" + (name?.let { " ($it)" } ?: "") else name ?: "Ohne Namen")
        append(" · ${f["model"]} · Version ${f["versionName"]}")
        if (!self && now - at >= TimeUnit.HOURS.toMillis(SILENT_H)) append(" · ⚠ meldet sich nicht")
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
