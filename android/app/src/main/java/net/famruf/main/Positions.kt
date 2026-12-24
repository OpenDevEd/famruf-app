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

    data class Pos(val id: String, val name: String, val lat: Double, val lon: Double, val acc: Double, val at: Long,
                   val bearing: Float? = null, val speed: Float? = null)

    /** Direction and speed while moving (0.0.46): only when Android knows them and the phone moves (> 0.5 m/s). */
    fun motion(loc: Location): Map<String, String> =
        if (loc.hasSpeed() && loc.speed > 0.5f && loc.hasBearing())
            mapOf("bearing" to loc.bearing.toInt().toString(), "speed" to "%.1f".format(java.util.Locale.ROOT, loc.speed))
        else emptyMap()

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
        ) + motion(loc)
        FcmSender.send(Config.alarmTopic(ctx), mapOf("type" to "position", "sealed" to SealedStatus.seal(f, k)),
            ttlSeconds = PERIOD_S.toInt() * 2)
    }

    /** Leaving the map or the outing: the others remove this phone's pin and track. */
    fun sendLeave(ctx: Context) {
        val k = CheckIn.key ?: return
        if (!Config.fcmSendConfigured) return
        FcmSender.send(Config.alarmTopic(ctx), mapOf("type" to "position-leave",
            "sealed" to SealedStatus.seal(mapOf("id" to Config.deviceId(ctx)), k)))
    }

    fun left(ctx: Context, data: Map<String, String>) {
        val k = CheckIn.key ?: return
        val id = data["sealed"]?.let { SealedStatus.open(it, k) }?.get("id") ?: return
        remove(ctx, id)
        DiagLog.i("A family phone left the map")
    }

    fun remove(ctx: Context, id: String) = synchronized(this) {
        val all = load(ctx); all.remove(id)
        prefs(ctx).edit().putString(KEY, all.toString()).apply()
        val tr = loadTracks(ctx); tr.remove(id); saveTracks(ctx, tr)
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
        val lat = f["lat"]?.toDoubleOrNull(); val lon = f["lon"]?.toDoubleOrNull()
        if (lat != null && lon != null) addTrack(ctx, id, lat, lon, f["at"]?.toLongOrNull() ?: System.currentTimeMillis(), f["name"] ?: "")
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
                o.optString("lon").toDoubleOrNull() ?: return@mapNotNull null, o.optString("acc").toDoubleOrNull() ?: 0.0, at,
                o.optString("bearing").toFloatOrNull(), o.optString("speed").toFloatOrNull())
        }.toList()
    }

    // --- Tracks (0.0.46): the last [TRACK_MIN] minutes per phone, only on this phone, for the map. ---

    const val TRACK_MIN = 30L
    private const val KEY_TRACKS = "tracks"
    const val OWN = "me"
    const val OMA = "oma"

    data class TrackPoint(val lat: Double, val lon: Double, val at: Long)

    /** Adds a point to [id]'s track and drops everything older than 30 min. */
    fun addTrack(ctx: Context, id: String, lat: Double, lon: Double, at: Long, name: String = "") = synchronized(this) {
        Traces.record(ctx, id, name, lat, lon, at)
        val all = loadTracks(ctx)
        val arr = all.optJSONArray(id) ?: org.json.JSONArray()
        val last = if (arr.length() > 0) arr.optJSONArray(arr.length() - 1) else null
        if (last == null || last.optDouble(0) != lat || last.optDouble(1) != lon)
            arr.put(org.json.JSONArray().put(lat).put(lon).put(at))
        all.put(id, arr)
        saveTracks(ctx, prune(all))
    }

    fun addOwn(ctx: Context, loc: Location) =
        addTrack(ctx, OWN, loc.latitude, loc.longitude, System.currentTimeMillis(), Config.name(ctx).ifBlank { "Ich" })

    fun tracks(ctx: Context): Map<String, List<TrackPoint>> = synchronized(this) {
        val all = prune(loadTracks(ctx))
        all.keys().asSequence().associateWith { id ->
            val arr = all.optJSONArray(id) ?: org.json.JSONArray()
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONArray(i)?.let { TrackPoint(it.optDouble(0), it.optDouble(1), it.optLong(2)) }
            }
        }
    }

    private fun prune(all: JSONObject): JSONObject {
        val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(TRACK_MIN)
        val out = JSONObject()
        for (id in all.keys()) {
            val arr = all.optJSONArray(id) ?: continue
            val kept = org.json.JSONArray()
            for (i in 0 until arr.length()) arr.optJSONArray(i)?.let { if (it.optLong(2) >= cutoff) kept.put(it) }
            if (kept.length() > 0) out.put(id, kept)
        }
        return out
    }

    private fun loadTracks(ctx: Context): JSONObject =
        prefs(ctx).getString(KEY_TRACKS, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun saveTracks(ctx: Context, o: JSONObject) = prefs(ctx).edit().putString(KEY_TRACKS, o.toString()).apply()

    private fun load(ctx: Context): JSONObject =
        prefs(ctx).getString(KEY, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
