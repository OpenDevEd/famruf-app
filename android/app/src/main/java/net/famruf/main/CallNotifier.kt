package net.famruf.main

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat

/**
 * Brings the call screen to the front with nobody touching the phone:
 *  1. a notification with a full-screen intent (opens the activity over the
 *     lock screen when the screen is off or locked);
 *  2. a direct activity start, which Android allows from the background only
 *     if the app holds the overlay permission (SYSTEM_ALERT_WINDOW).
 * Step 0 tests which of the two works on which phone, in which state.
 */
object CallNotifier {
    const val CHANNEL_ID = "incoming_call_v1"
    private const val NOTIFICATION_ID = 1001

    fun createChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID, ctx.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    fun showIncoming(ctx: Context, room: String, from: String) {
        val intent = CallActivity.intent(ctx, room, caller = false, from = from)
        val pi = PendingIntent.getActivity(
            ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(ctx.getString(R.string.incoming_call))
            .setContentText(ctx.getString(R.string.connecting))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setOngoing(true)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()

        val nm = ctx.getSystemService(NotificationManager::class.java)
        val fsiAllowed = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
        val overlay = Settings.canDrawOverlays(ctx)
        DiagLog.i("Incoming call: notifications=${nm.areNotificationsEnabled()} " +
            "fullScreenIntent=$fsiAllowed overlay=$overlay")

        runCatching { nm.notify(NOTIFICATION_ID, notification) }
            .onFailure { DiagLog.e("notify failed", it) }

        if (overlay) {
            runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onSuccess { DiagLog.i("Direct activity start requested (overlay permission)") }
                .onFailure { DiagLog.e("Direct activity start failed", it) }
        }
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}
