package net.famruf.main

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Check-ins (telemetry level 1, build plan step 2).
 *
 * Omatelefon: reports its status every [PERIOD_MIN] minutes (WorkManager,
 * plus the fall-detection service, which is awake anyway) to the family
 * topic, sealed with [SealedStatus].
 *
 * Family phones: store the last report; a watcher warns when nothing has
 * arrived for [STALE_MIN] minutes, when the battery is low, or when fall
 * detection is not running. Each warning once per problem; a notice when it
 * is solved. Rules: states, not traces; nothing kept but the latest state
 * (security-audit.md, telemetry).
 */
object CheckIn {
    const val PERIOD_MIN = 15L
    const val STALE_MIN = 60L
    private const val LOW_BATTERY = 15
    private const val WORK_SEND = "checkin-send"
    private const val WORK_WATCH = "checkin-watch"
    private const val CHANNEL = "status_v1"
    private const val PREFS = "famruf"
    private const val KEY_LAST_SENT = "checkin_last_sent"

    val key: ByteArray? by lazy {
        BuildConfig.E2EE_KEY.takeIf { it.isNotEmpty() }?.let(SealedStatus::key)
    }

    /** After start, role change or boot: run the worker that fits the role. */
    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        when (Config.role(ctx)) {
            Config.Role.CALLEE -> {
                wm.cancelUniqueWork(WORK_WATCH)
                wm.enqueueUniquePeriodicWork(WORK_SEND, ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<CheckInSendWorker>(PERIOD_MIN, TimeUnit.MINUTES)
                        .setConstraints(net).build())
            }
            Config.Role.CALLER -> {
                wm.cancelUniqueWork(WORK_SEND)
                wm.enqueueUniquePeriodicWork(WORK_WATCH, ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<CheckInWatchWorker>(PERIOD_MIN, TimeUnit.MINUTES).build())
            }
            Config.Role.NONE -> { wm.cancelUniqueWork(WORK_SEND); wm.cancelUniqueWork(WORK_WATCH) }
        }
    }

    // --- Omatelefon ---

    /** Blocking (network). [reason]: periodic, start, request. */
    fun send(ctx: Context, reason: String) {
        if (Config.role(ctx) != Config.Role.CALLEE || !Config.fcmSendConfigured) return
        val now = System.currentTimeMillis()
        val fields = PhoneStatus.own(ctx) + mapOf("reason" to reason, "sent" to now.toString())
        val data = key?.let { mapOf("type" to "status", "sealed" to SealedStatus.seal(fields, it)) } ?: fields
        FcmSender.send(Config.alarmTopic(ctx), data, ttlSeconds = (PERIOD_MIN * 60).toInt())
        prefs(ctx).edit().putLong(KEY_LAST_SENT, now).apply()
        DiagLog.i("Check-in sent ($reason, ${if (key != null) "sealed" else "plain"})")
        CrashReporter.reportPending(ctx)
        Events.flush(ctx)
    }

    /** Sends only if the last check-in is older than the period (several triggers). */
    fun sendIfDue(ctx: Context) {
        val last = prefs(ctx).getLong(KEY_LAST_SENT, 0)
        if (System.currentTimeMillis() - last >= TimeUnit.MINUTES.toMillis(PERIOD_MIN - 1)) send(ctx, "periodic")
    }

    // --- Family phone ---

    /** A status message arrived; returns false if it could not be read. */
    fun received(ctx: Context, data: Map<String, String>): Boolean {
        val fields = data["sealed"]?.let { s ->
            val k = key ?: run { DiagLog.w("Sealed check-in, but this build has no key"); return false }
            SealedStatus.open(s, k) ?: run { DiagLog.w("Check-in could not be opened (other key?)"); return false }
        } ?: data
        PhoneStatus.store(ctx, fields)
        evaluate(ctx, fields)
        return true
    }

    /** Warnings that depend on the content: battery, fall detection; and „wieder erreichbar“. */
    private fun evaluate(ctx: Context, f: Map<String, String>) {
        problem(ctx, "offline", false, "Omatelefon wieder erreichbar", "Es meldet sich wieder.")
        val battery = f["battery"]?.toIntOrNull()
        val charging = f["charging"] == "1"
        val low = battery != null && battery <= LOW_BATTERY && !charging
        val ok = battery == null || charging || battery > LOW_BATTERY + 5
        if (low) problem(ctx, "battery", true, "Omatelefon: Akku $battery %", "Bitte das Omatelefon aufladen.")
        else if (ok) problem(ctx, "battery", false, "Omatelefon wird geladen oder hat genug Akku", "Akku ${battery ?: "?"} %")
        val fallStopped = f["fall"]?.contains("läuft nicht") == true
        problem(ctx, "fall", fallStopped, "Omatelefon: Sturzerkennung läuft nicht",
            if (fallStopped) "Sie ist eingeschaltet, aber nicht aktiv. Bitte die App auf dem Omatelefon öffnen."
            else "Sturzerkennung läuft wieder.")
    }

    /** Called by the watcher: nothing heard for too long? */
    fun checkStale(ctx: Context) {
        val at = PhoneStatus.lastAt(ctx)
        if (at == 0L) return
        val minutes = TimeUnit.MILLISECONDS.toMinutes(System.currentTimeMillis() - at)
        if (minutes >= STALE_MIN) problem(ctx, "offline", true, "Omatelefon meldet sich nicht",
            "Letzte Meldung um ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))} " +
                "(vor $minutes min). Akku leer, ausgeschaltet oder kein Netz?")
    }

    fun isStale(ctx: Context): Boolean {
        val at = PhoneStatus.lastAt(ctx)
        return at != 0L && System.currentTimeMillis() - at >= TimeUnit.MINUTES.toMillis(STALE_MIN)
    }

    /** Notify once when a problem starts; once (quietly) when it ends. */
    private fun problem(ctx: Context, what: String, active: Boolean, title: String, text: String) {
        val p = prefs(ctx)
        val k = "checkin_problem_$what"
        if (p.getBoolean(k, false) == active) return
        p.edit().putBoolean(k, active).apply()
        DiagLog.w("Check-in: $what ${if (active) "PROBLEM" else "resolved"}")
        notify(ctx, what.hashCode() and 0xfff or 0x3000, title, text, loud = active)
    }

    internal fun notify(ctx: Context, id: Int, title: String, text: String, loud: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Omatelefon-Status",
            NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, HomeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true)
            .setSilent(!loud)
            .build()
        runCatching { nm.notify(id, n) }.onFailure { DiagLog.w("Notification failed: ${it.message}") }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

class CheckInSendWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching { CheckIn.sendIfDue(applicationContext) }
            .fold({ Result.success() }, { DiagLog.e("Check-in failed", it); Result.retry() })
    }
}

class CheckInWatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        CheckIn.checkStale(applicationContext)
        withContext(Dispatchers.IO) {
            runCatching { Members.sendIfDue(applicationContext) }.onFailure { DiagLog.w("Family report failed: ${it.message}") }
        }
        Members.checkSilent(applicationContext)
        return Result.success()
    }
}
