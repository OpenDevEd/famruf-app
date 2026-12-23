package net.famruf.main

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Build
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Family phones on the map screen share their position with each other
 * (0.0.41). Being on the screen is the consent: while [MapActivity] is
 * open, this phone sends its position every [PERIOD_S] seconds, sealed, to
 * the family topic, with no notification on the others; it stops when the
 * screen is left. Each phone keeps only the latest position per phone and
 * shows positions younger than [SHOW_MIN] minutes. The Omatelefon is not
 * part of this: it is asked separately, and shows a notice (Locator).
 */
object Positions {
    const val PERIOD_S = 30L
    const val SHOW_MIN = 15L
    private const val PREFS = "famruf"
    private const val KEY = "positions"

    data class Pos(val id: String, val name: String, val lat: Double, val lon: Double, val acc: Double, val at: Long)

    /** Blocking (network). */
    fun send(ctx: Context, loc: Location) {
        val k = CheckIn.key ?: return
        if (!Config.fcmSendConfigured) return
        val f = mapOf(
            "id" to Config.deviceId(ctx),
            "name" to Config.name(ctx).ifBlank { Build.MODEL },
            "lat" to "%.6f".format(java.util.Locale.ROOT, loc.latitude),
            "lon" to "%.6f".format(java.util.Locale.ROOT, loc.longitude),
            "acc" to loc.accuracy.toInt().toString(),
            "at" to System.currentTimeMillis().toString(),
        )
        FcmSender.send(Config.alarmTopic(ctx), mapOf("type" to "position", "sealed" to SealedStatus.seal(f, k)),
            ttlSeconds = PERIOD_S.toInt() * 2)
    }

    fun received(ctx: Context, data: Map<String, String>) {
        val k = CheckIn.key ?: return
        val f = data["sealed"]?.let { SealedStatus.open(it, k) } ?: return
        val id = f["id"] ?: return
        if (id == Config.deviceId(ctx)) return
        synchronized(this) {
            val all = load(ctx)
            all.put(id, JSONObject(f))
            prefs(ctx).edit().putString(KEY, all.toString()).apply()
        }
    }

    /** The other family phones' recent positions. */
    fun recent(ctx: Context): List<Pos> {
        val all = load(ctx)
        val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(SHOW_MIN)
        return all.keys().asSequence().mapNotNull { id ->
            val o = all.optJSONObject(id) ?: return@mapNotNull null
            val at = o.optString("at").toLongOrNull() ?: return@mapNotNull null
            if (at < cutoff) return@mapNotNull null
            Pos(id, o.optString("name"), o.optString("lat").toDoubleOrNull() ?: return@mapNotNull null,
                o.optString("lon").toDoubleOrNull() ?: return@mapNotNull null, o.optString("acc").toDoubleOrNull() ?: 0.0, at)
        }.toList()
    }

    private fun load(ctx: Context): JSONObject =
        prefs(ctx).getString(KEY, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
