package net.famruf.main

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.util.UUID

/**
 * The alarm path of step 0b.
 *
 * A's phone: a detected fall first asks the person ([askPerson] →
 * FallCheckActivity); only if nobody answers is the alarm sent ([sendAlarm]):
 * an FCM message to B's alarm topic, and A's phone joins the call room with
 * its microphone open.
 *
 * B's phone: the alarm message opens AlarmActivity ([showAlarm]), which rings
 * at full volume through silent mode until B accepts or silences it.
 */
object FallAlarm {
    const val CHANNEL_SERVICE = "fall_service_v1"
    const val CHANNEL_ALERT = "alarm_v1"
    private const val ID_CHECK = 2002
    private const val ID_ALARM = 2003

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(
            CHANNEL_SERVICE, ctx.getString(R.string.channel_fall_service), NotificationManager.IMPORTANCE_LOW
        ))
        // Silent channel: the activities play the sound themselves on the
        // alarm stream; the channel only carries the full-screen intent.
        nm.createNotificationChannel(NotificationChannel(
            CHANNEL_ALERT, ctx.getString(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        })
    }

    /** A's phone: bring up „Alles in Ordnung?" with nobody touching the phone. */
    fun askPerson(ctx: Context, reason: String) {
        wakeBriefly(ctx)
        val intent = Intent(ctx, FallCheckActivity::class.java).putExtra("reason", reason)
        bringUp(ctx, intent, ID_CHECK, ctx.getString(R.string.fall_question), "Sturz erkannt")
    }

    /** A's phone: send the alarm to B and join the room. Returns the room. */
    fun sendAlarm(ctx: Context, reason: String): String {
        val room = "alarm-" + UUID.randomUUID().toString().take(8)
        FcmSender.send(Config.alarmTopic(ctx), mapOf(
            "type" to "alarm",
            "reason" to reason,
            "room" to room,
            "caller" to Build.MODEL,
            "name" to Config.name(ctx),
            "sent" to System.currentTimeMillis().toString(),
        ))
        DiagLog.i("Alarm sent to ${Config.alarmTopic(ctx)} (reason=$reason, room=$room)")
        return room
    }

    /** B's phone: an alarm (or a normal call from the Omatelefon, reason "call") arrived. */
    fun showAlarm(ctx: Context, room: String, reason: String, from: String, name: String) {
        wakeBriefly(ctx)
        val intent = AlarmActivity.intent(ctx, room, reason, from, name)
        val title = if (AlarmActivity.isCall(reason)) "Anruf" else ctx.getString(R.string.alarm_title)
        bringUp(ctx, intent, ID_ALARM, title, AlarmActivity.spoken(reason, name))
    }

    fun cancelNotifications(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.cancel(ID_CHECK)
        nm.cancel(ID_ALARM)
    }

    private fun bringUp(ctx: Context, intent: Intent, id: Int, title: String, text: String) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setOngoing(true)
            .setTimeoutAfter(5 * 60_000)
            .build()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(id, n) }.onFailure { DiagLog.e("Alarm notification failed", it) }
        if (Settings.canDrawOverlays(ctx)) {
            runCatching { ctx.startActivity(intent) }
                .onFailure { DiagLog.e("Direct activity start failed", it) }
        }
    }

    /** Keep the processor awake long enough for the screen to come up. */
    private fun wakeBriefly(ctx: Context) {
        runCatching {
            ctx.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "famruf:alarm")
                .acquire(15_000)
        }
    }
}
