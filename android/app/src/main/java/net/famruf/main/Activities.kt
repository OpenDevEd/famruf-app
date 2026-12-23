package net.famruf.main

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * Activity recognition on the Omatelefon (0.0.27): still, on foot, running,
 * cycling, in a vehicle. Off by default („Aktivität für die Familie
 * freigeben“). Nothing is recorded while it is off. When on, only the
 * current and the previous activity are kept on the phone; they leave it
 * only inside the sealed check-in and the answer to „Omatelefon orten“
 * (which is shown on the Omatelefon as a notification).
 */
object Activities {
    private const val PREFS = "famruf"
    private const val KEY = "activity_state"
    private const val REQUEST = 0x3400

    private val TYPES = mapOf(
        DetectedActivity.STILL to ActivityState.STILL,
        DetectedActivity.WALKING to ActivityState.WALKING,
        DetectedActivity.RUNNING to ActivityState.RUNNING,
        DetectedActivity.ON_BICYCLE to ActivityState.BICYCLE,
        DetectedActivity.IN_VEHICLE to ActivityState.VEHICLE,
    )

    fun permission(): String = if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION
        else "com.google.android.gms.permission.ACTIVITY_RECOGNITION"

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED

    /** Register or unregister to match the switch. Safe to call often (app start, switch, permission). */
    @SuppressLint("MissingPermission")
    fun sync(ctx: Context) {
        val on = Config.role(ctx) == Config.Role.CALLEE && Config.activitySharing(ctx) && hasPermission(ctx)
        val client = ActivityRecognition.getClient(ctx)
        if (on) {
            val transitions = TYPES.keys.map { t ->
                ActivityTransition.Builder().setActivityType(t)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
            }
            runCatching {
                client.requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pending(ctx))
                    .addOnFailureListener { DiagLog.e("Activity recognition could not start", it) }
            }.onFailure { DiagLog.e("Activity recognition could not start", it) }
        } else {
            runCatching { client.removeActivityTransitionUpdates(pending(ctx)) }
            if (!Config.activitySharing(ctx)) prefs(ctx).edit().remove(KEY).apply()
        }
    }

    /** Google's results must be able to fill in the intent, so it is mutable (explicit, to our receiver). */
    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQUEST, Intent(ctx, ActivityReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))

    fun received(ctx: Context, intent: Intent) {
        if (!Config.activitySharing(ctx) || !ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        var s = state(ctx)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtimeNanos()
        for (e in result.transitionEvents) {
            if (e.transitionType != ActivityTransition.ACTIVITY_TRANSITION_ENTER) continue
            val act = TYPES[e.activityType] ?: continue
            s = s.entered(act, nowWall - (nowElapsed - e.elapsedRealTimeNanos) / 1_000_000)
        }
        prefs(ctx).edit().putString(KEY, SealedStatus.encode(s.fields())).apply()
        DiagLog.i("Activity: ${ActivityState.LABELS[s.act] ?: s.act}")
    }

    private fun state(ctx: Context): ActivityState =
        prefs(ctx).getString(KEY, null)?.let { runCatching { ActivityState.from(SealedStatus.decode(it)) }.getOrNull() }
            ?: ActivityState()

    /** What the Omatelefon reports: the activity, or why there is none. */
    fun fields(ctx: Context): Map<String, String> = when {
        !Config.activitySharing(ctx) -> mapOf("act" to ActivityState.OFF)
        !hasPermission(ctx) -> mapOf("act" to ActivityState.NO_PERMISSION)
        else -> state(ctx).fields()
    }

    /** Line for a screen (also on the Omatelefon, so A sees what is shared). */
    fun line(f: Map<String, String>): String? = ActivityState.line(f) { at ->
        if (at <= 0) "?" else android.text.format.DateUtils.getRelativeTimeSpanString(
            at, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString() +
            " (" + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at)) + ")"
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = Activities.received(ctx, intent)
}
