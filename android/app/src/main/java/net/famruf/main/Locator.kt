package net.famruf.main

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Tasks
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * „Omatelefon orten“ (0.0.22): a family phone asks, the Omatelefon answers
 * with its location (only if location sharing is switched on there) and
 * when it last moved. Every request is shown on the Omatelefon as a
 * notification („Paul hat Standort und Aktivität abgefragt“). The answer is
 * sealed like the check-ins; only the latest answer is kept.
 */
object Locator {
    private const val PREFS = "famruf"
    private const val KEY_LOC = "oma_location"
    private const val KEY_ASKED = "oma_location_asked"
    private const val CHANNEL_INFO = "location_info_v1"
    private const val KEY_ASKED_BY = "asked_by"
    private const val KEY_ASKED_AT = "asked_at"
    private const val KEY_OUTING_UNTIL = "outing_until"
    private const val KEY_OMA_LEFT = "oma_left_at"
    private const val ID_ASKED = 0x3200
    private const val ID_ANSWER = 0x3201

    // --- Family phone ---

    /**
     * Blocking (network). [outing]: from the map screen (0.0.42): the first
     * such request starts an outing on the Omatelefon (one notice, then
     * [OUTING_H] hours without further notices); while it lasts, the map
     * asks again every [OUTING_EVERY_MIN] minutes.
     */
    fun request(ctx: Context, outing: Boolean = false, auto: Boolean = false) {
        val by = Config.name(ctx).ifBlank { Build.MODEL }
        val sent = System.currentTimeMillis().toString()
        val fields = mapOf("by" to by) + (if (outing) mapOf("outing" to "1") else emptyMap()) +
            (if (auto) mapOf("auto" to "1") else emptyMap())
        val data = CheckIn.key?.let {
            mapOf("type" to "locate-request", "sealed" to SealedStatus.seal(fields, it), "sent" to sent)
        } ?: (mapOf("type" to "locate-request", "sent" to sent) + fields)
        FcmSender.send(Config.topic(ctx), data)
        val now = System.currentTimeMillis()
        prefs(ctx).edit().putLong(KEY_ASKED, now).apply()
        if (outing && outingUntil(ctx) < now) prefs(ctx).edit().putLong(KEY_OUTING_UNTIL, now + TimeUnit.HOURS.toMillis(OUTING_H)).apply()
        if (outing && !auto) prefs(ctx).edit().putLong(KEY_OMA_LEFT, 0).apply() // asked by a person: she may rejoin
        DiagLog.i("Location requested from the Omatelefon" + if (outing) " (outing)" else "")
    }

    const val OUTING_H = 4L
    const val OUTING_EVERY_MIN = 2L

    /** Until when the outing runs (on either phone); 0 or past if none. */
    fun outingUntil(ctx: Context): Long = prefs(ctx).getLong(KEY_OUTING_UNTIL, 0)

    fun outingActive(ctx: Context) = outingUntil(ctx) > System.currentTimeMillis()

    /**
     * Omatelefon: leave the outing (0.0.48). She stops sharing; the family
     * phones are told, stop asking her and take her off the map, and carry
     * on with each other. A later tap on „Omatelefon verfolgen“ asks her
     * again, with a notice.
     */
    fun leaveOuting(ctx: Context) {
        prefs(ctx).edit().putLong(KEY_OUTING_UNTIL, 0).apply()
        DiagLog.i("The Omatelefon left the outing")
        Thread { runCatching { FcmSender.send(Config.alarmTopic(ctx), mapOf("type" to "outing-left")) } }.start()
        Events.report(ctx, "outing-left", "Das Omatelefon hat den Ausflug verlassen: der Standort wird wieder nur mit Hinweis geteilt", problem = false)
    }

    /** Family phone: the Omatelefon left the outing (until someone asks her again). */
    fun setOmaLeft(ctx: Context) = prefs(ctx).edit().putLong(KEY_OMA_LEFT, System.currentTimeMillis()).apply()

    fun omaLeft(ctx: Context): Boolean = prefs(ctx).getLong(KEY_OMA_LEFT, 0) > 0

    /** Family phone: the request counted for an outing that the Omatelefon ended; forget it. */
    fun forgetOuting(ctx: Context) = prefs(ctx).edit().putLong(KEY_OUTING_UNTIL, 0).apply()

    fun timeOf(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

    fun received(ctx: Context, data: Map<String, String>) {
        val f = data["sealed"]?.let { s ->
            val k = CheckIn.key ?: run { DiagLog.w("Sealed location, but this build has no key"); return }
            SealedStatus.open(s, k) ?: run { DiagLog.w("Location could not be opened"); return }
        } ?: data
        prefs(ctx).edit().putString(KEY_LOC, SealedStatus.encode(f)).putLong(KEY_ASKED, 0).apply()
        val lat = f["lat"]?.toDoubleOrNull(); val lon = f["lon"]?.toDoubleOrNull()
        if (lat != null && lon != null) Positions.addTrack(ctx, Positions.OMA, lat, lon,
            f["fixAt"]?.toLongOrNull() ?: System.currentTimeMillis(), f["name"]?.ifBlank { null } ?: "Omatelefon")
        DiagLog.i("Location received (${f["error"] ?: "±${f["acc"]} m"})")
        val text = shown(ctx)
        val n = NotificationCompat.Builder(ctx, channel(ctx))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Omatelefon: Standort")
            .setContentText(text.lineSequence().firstOrNull { it.startsWith("Plus Code") } ?: text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(mapIntent(ctx)?.let {
                PendingIntent.getActivity(ctx, ID_ANSWER, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            } ?: PendingIntent.getActivity(ctx, ID_ANSWER, Intent(ctx, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_ANSWER, n) }
    }

    fun last(ctx: Context): Map<String, String>? =
        prefs(ctx).getString(KEY_LOC, null)?.let { runCatching { SealedStatus.decode(it) }.getOrNull() }

    /** The lines for the family phone's screen. */
    fun shown(ctx: Context): String {
        val asked = prefs(ctx).getLong(KEY_ASKED, 0)
        val now = System.currentTimeMillis()
        val waiting = if (asked != 0L && now - asked < TimeUnit.MINUTES.toMillis(2)) "Standort wird abgefragt …\n" else ""
        val f = last(ctx) ?: return waiting + "Standort: noch nicht abgefragt"
        val lines = mutableListOf<String>()
        when (f["error"]) {
            null -> {
                val at = f["fixAt"]?.toLongOrNull() ?: 0
                lines += "Standort: ${ago(at, now)}, Genauigkeit ±${f["acc"]} m"
                place(f)?.let { lines += it }
            }
            "off" -> lines += "Standort: auf dem Omatelefon nicht freigegeben"
            "permission" -> lines += "Standort: auf dem Omatelefon nicht erlaubt (Prüfliste dort)"
            "disabled" -> lines += "Standort: auf dem Omatelefon ist Standort ausgeschaltet"
            else -> lines += "Standort: nicht gefunden (${f["error"]})"
        }
        lines += movedLine(f["moved"]?.toLongOrNull() ?: 0, f["fall"], now)
        Activities.line(f)?.let { lines += it }
        f["answeredAt"]?.toLongOrNull()?.let { lines += "Antwort ${ago(it, now)}" }
        return waiting + lines.joinToString("\n")
    }

    fun movedLine(moved: Long, fall: String?, now: Long = System.currentTimeMillis()): String =
        if (moved > 0) "Zuletzt bewegt: ${ago(moved, now)}"
        else "Zuletzt bewegt: unbekannt" + if (fall == "aus") " (Sturzerkennung aus)" else ""

    /** „Plus Code: 9F4MGCH7+2V5 · 52.520008, 13.404954“, or null without a position. */
    private fun place(f: Map<String, String>): String? {
        val lat = f["lat"]?.toDoubleOrNull() ?: return null
        val lon = f["lon"]?.toDoubleOrNull() ?: return null
        return "Plus Code: ${PlusCode.encode(lat, lon)} · ${f["lat"]}, ${f["lon"]}"
    }

    /** Text to copy: the plus code and the coordinates. */
    fun copyText(ctx: Context): String? = last(ctx)?.let { place(it)?.removePrefix("Plus Code: ") }

    /** Opens the location in a map app (the user picks which). */
    fun mapIntent(ctx: Context): Intent? {
        val f = last(ctx) ?: return null
        val lat = f["lat"] ?: return null
        val lon = f["lon"] ?: return null
        return Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(Omatelefon)"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun ago(at: Long, now: Long): String =
        if (at <= 0) "?" else DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString() +
            " (" + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at)) + ")"

    // --- Omatelefon ---

    /** Who asked, from a (possibly sealed) request. */
    fun requester(data: Map<String, String>): String = requestFields(data)["by"] ?: ""

    /** Whether the request comes from the map screen (an outing). */
    fun isOuting(data: Map<String, String>): Boolean = requestFields(data)["outing"] == "1"

    /** A request the outing service sends by itself (every 2 min), not a person's tap. */
    fun isAuto(data: Map<String, String>): Boolean = requestFields(data)["auto"] == "1"

    private fun requestFields(data: Map<String, String>): Map<String, String> =
        data["sealed"]?.let { s -> CheckIn.key?.let { SealedStatus.open(s, it) } } ?: data

    /** A family phone asked. Blocking (location up to ~30 s, then network); call off the main thread. */
    fun answer(ctx: Context, by: String, outing: Boolean = false) {
        val now = System.currentTimeMillis()
        when {
            outing && outingActive(ctx) -> DiagLog.i("Location requested during the outing (no notice)")
            outing -> {
                prefs(ctx).edit().putLong(KEY_OUTING_UNTIL, now + TimeUnit.HOURS.toMillis(OUTING_H)).apply()
                showAsked(ctx, by, outingUntil(ctx))
            }
            else -> showAsked(ctx, by)
        }
        val fields = Activities.fields(ctx).toMutableMap()
        fields += mapOf(
            "type" to "location",
            "moved" to Movement.lastMoved(ctx).toString(),
            "fall" to if (Config.fallDetection(ctx)) "an" else "aus",
            "name" to Config.name(ctx),
        )
        when {
            !Config.locationSharing(ctx) -> fields["error"] = "off"
            !hasPermission(ctx) -> fields["error"] = "permission"
            !enabled(ctx) -> fields["error"] = "disabled"
            else -> {
                val loc = runCatching { locate(ctx) }.onFailure { DiagLog.e("Location failed", it) }.getOrNull()
                if (loc == null) fields["error"] = "none" else {
                    fields["lat"] = "%.6f".format(java.util.Locale.ROOT, loc.latitude)
                    fields["lon"] = "%.6f".format(java.util.Locale.ROOT, loc.longitude)
                    fields["acc"] = loc.accuracy.toInt().toString()
                    fields["fixAt"] = loc.time.toString()
                    fields += Positions.motion(loc)
                }
            }
        }
        fields["answeredAt"] = System.currentTimeMillis().toString()
        val data = CheckIn.key?.let { mapOf("type" to "location", "sealed" to SealedStatus.seal(fields, it)) } ?: fields
        FcmSender.send(Config.alarmTopic(ctx), data, ttlSeconds = 600)
        DiagLog.i("Location answered (${fields["error"] ?: "±${fields["acc"]} m"})")
    }

    @SuppressLint("MissingPermission")
    private fun locate(ctx: Context): Location? {
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        val req = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setDurationMillis(30_000)
            .setMaxUpdateAgeMillis(60_000)
            .build()
        val fresh = runCatching { Tasks.await(client.getCurrentLocation(req, null), 35, TimeUnit.SECONDS) }.getOrNull()
        return fresh ?: runCatching { Tasks.await(client.lastLocation, 5, TimeUnit.SECONDS) }.getOrNull()
    }

    fun hasPermission(ctx: Context): Boolean {
        val fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine && hasBackground(ctx)
    }

    fun hasForeground(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(ctx: Context): Boolean = Build.VERSION.SDK_INT < 29 ||
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun enabled(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 28 || ctx.getSystemService(LocationManager::class.java).isLocationEnabled

    /** On the Omatelefon: who asked, so it is never done unseen. */
    private fun showAsked(ctx: Context, by: String, outingUntil: Long = 0) {
        val who = by.ifBlank { "Die Familie" }
        val shared = listOfNotNull(
            "Standort".takeIf { Config.locationSharing(ctx) },
            "Aktivität".takeIf { Config.activitySharing(ctx) })
        val text = when {
            outingUntil > 0 && Config.locationSharing(ctx) -> "$who verfolgt den Standort für einen Ausflug. " +
                "Bis ${timeOf(outingUntil)} (4 Stunden) wird er ohne weitere Hinweise geteilt. Verlassen: „…“ → „Ausflug verlassen“."
            outingUntil > 0 -> "$who möchte den Standort für einen Ausflug verfolgen, aber er ist nicht freigegeben."
            shared.isEmpty() -> "$who hat nachgefragt, wann das Telefon zuletzt bewegt wurde (Standort und Aktivität sind nicht freigegeben)."
            else -> "$who hat ${shared.joinToString(" und ")} abgefragt."
        }
        DiagLog.i("Location/activity requested by a family phone")
        prefs(ctx).edit().putString(KEY_ASKED_BY, who).putLong(KEY_ASKED_AT, System.currentTimeMillis()).apply()
        val n = NotificationCompat.Builder(ctx, channel(ctx))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Famruf")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "$text ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())}"))
            .setContentIntent(PendingIntent.getActivity(ctx, ID_ASKED, Intent(ctx, HomeActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_ASKED, n) }
    }

    /** Omatelefon: „Paul hat um 10:42 nachgefragt“ for a day after a request; null otherwise. */
    fun lastAsked(ctx: Context): String? {
        if (outingActive(ctx) && Config.locationSharing(ctx))
            return "Ausflug: ${prefs(ctx).getString(KEY_ASKED_BY, "")} verfolgt den Standort bis ${timeOf(outingUntil(ctx))}."
        val at = prefs(ctx).getLong(KEY_ASKED_AT, 0)
        if (at == 0L || System.currentTimeMillis() - at > TimeUnit.DAYS.toMillis(1)) return null
        val what = listOfNotNull("Standort".takeIf { Config.locationSharing(ctx) },
            "Aktivität".takeIf { Config.activitySharing(ctx) }).joinToString(" und ").ifEmpty { "Bewegung" }
        return "${prefs(ctx).getString(KEY_ASKED_BY, "")} hat ${ago(at, System.currentTimeMillis())} nach $what gefragt."
    }

    private fun channel(ctx: Context): String {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_INFO, "Standort und Aktivität", NotificationManager.IMPORTANCE_DEFAULT))
        return CHANNEL_INFO
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
