package net.famruf.main

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Self-update of the test app (step 0b). An FCM message of type "update"
 * (tools/publish-update.py) names a newer version, a download URL and the
 * authentication tag of the encrypted file. A background job downloads it,
 * checks it ([UpdateBlob]), checks the APK inside (package and version) and
 * installs it with PackageInstaller.
 *
 * Android 12+: without asking, once this app is the installer of record of
 * itself, i.e. from the second self-update on. The first one (after an
 * install by adb, Drive or Files) needs one tap on „Installieren".
 * Never during a call, a fall check or an alarm: the job waits.
 */
object Updater {
    private const val WORK = "self-update"
    private const val ID_NOTIFY = 2010

    /** Counts open call, fall-check and alarm screens. */
    val busy = AtomicInteger(0)

    val configured: Boolean get() = BuildConfig.UPDATE_KEY.length == 128

    // --- What the main screen shows about a running update (0.0.21) ---

    private const val PREFS = "famruf"
    private const val KEY_STATE = "update_state"
    private const val KEY_STATE_VC = "update_state_vc"
    private const val KEY_NEEDS_CONFIRM = "update_needs_confirm"
    private const val CHANNEL_UPDATE = "update_v1"

    /** The installer's confirmation screen, while the process lives. */
    @Volatile var pendingConfirm: Intent? = null

    /** Set by the main screen while it is open. */
    @Volatile var screenOpen = false

    fun setState(ctx: Context, vc: Int, text: String, needsConfirm: Boolean = false) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STATE, text).putInt(KEY_STATE_VC, vc)
            .putBoolean(KEY_NEEDS_CONFIRM, needsConfirm).apply()
    }

    /** One line for the main screen, or null if no update is under way. */
    fun state(ctx: Context): String? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getInt(KEY_STATE_VC, 0) <= BuildConfig.VERSION_CODE) return null
        return p.getString(KEY_STATE, null)
    }

    fun needsConfirm(ctx: Context): Boolean = state(ctx) != null &&
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_NEEDS_CONFIRM, false)

    /**
     * „Jetzt installieren“ on the main screen: opens the installer's
     * confirmation; if the process was restarted since, installs the
     * downloaded file again, which asks again (in the foreground).
     */
    fun confirmNow(activity: android.app.Activity) {
        val vc = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_STATE_VC, 0)
        setState(activity, vc, "Installation wird gestartet … (Android fragt gleich nach)")
        DiagLog.i("„Jetzt installieren“ tapped")
        pendingConfirm?.let { c ->
            runCatching { activity.startActivity(Intent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return }
                .onFailure { DiagLog.e("Could not open the installer", it) }
        }
        val apk = File(File(activity.cacheDir, "update"), "update.apk")
        if (!apk.exists()) { DiagLog.w("No downloaded update; checking again"); Thread { runCatching { checkNow(activity) } }.start(); return }
        Thread { runCatching { install(activity, apk) }.onFailure { DiagLog.e("Install failed", it) } }.start()
    }

    fun onMessage(ctx: Context, data: Map<String, String>) {
        val vc = data["versionCode"]?.toIntOrNull() ?: return
        if (vc <= BuildConfig.VERSION_CODE) {
            DiagLog.i("Update ${data["versionName"]} ($vc) announced: already up to date")
            return
        }
        if (!configured) { DiagLog.w("Update announced, but this build has no update key"); return }
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getInt(KEY_STATE_VC, 0) == vc && needsConfirm(ctx) && File(File(ctx.cacheDir, "update"), "update.apk").exists()) {
            DiagLog.i("Update ${data["versionName"]} already downloaded: waiting for „Jetzt installieren“")
            return
        }
        DiagLog.i("Update ${data["versionName"]} ($vc) announced: downloading in the background")
        setState(ctx, vc, "Update ${data["versionName"]}: wartet auf Netz …")
        val req = OneTimeWorkRequestBuilder<UpdateWorker>()
            .setInputData(workDataOf(
                "versionCode" to vc, "versionName" to data["versionName"],
                "url" to data["url"], "tag" to data["tag"],
            ))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 60, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, req)
    }

    /**
     * „Nach Updates suchen“: reads the public manifest (version, URL, tag of
     * the encrypted file; tools/publish-update.py) and starts the download if
     * it is newer. Blocking: call off the main thread. Returns a short German
     * message for the screen.
     */
    fun checkNow(ctx: Context): String {
        if (!configured || BuildConfig.UPDATE_MANIFEST_URL.isEmpty()) return "Updates nicht eingerichtet"
        val text = fetchText(BuildConfig.UPDATE_MANIFEST_URL)
        val j = org.json.JSONObject(text)
        val vc = j.getInt("versionCode")
        val vn = j.optString("versionName", "?")
        if (vc <= BuildConfig.VERSION_CODE) {
            DiagLog.i("Update check: $vn is the newest; this is ${BuildConfig.VERSION_NAME}")
            return "Aktuell (${BuildConfig.VERSION_NAME})"
        }
        onMessage(ctx, mapOf("versionCode" to vc.toString(), "versionName" to vn,
            "url" to j.getString("url"), "tag" to j.getString("tag")))
        return "Neue Version $vn wird geladen (Fortschritt oben, unter der Version)"
    }

    private fun fetchText(url: String): String {
        var u = java.net.URL(url)
        repeat(5) {
            val c = (u.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 15_000; instanceFollowRedirects = true
            }
            when (c.responseCode) {
                in 300..399 -> { u = java.net.URL(u, c.getHeaderField("Location")); c.disconnect() }
                200 -> return c.inputStream.bufferedReader().use { it.readText() }
                else -> throw java.io.IOException("HTTP ${c.responseCode}")
            }
        }
        throw java.io.IOException("too many redirects")
    }

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    fun installSettings(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${ctx.packageName}"))

    internal fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_OTHER)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val status = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateStatusReceiver::class.java), flags)
            s.commit(status.intentSender)
        }
        DiagLog.i("Update handed to the package installer (session $id)")
    }

    /** The phone may be lying unattended: a notification that opens the main screen with the button. */
    internal fun notifyTapNeeded(ctx: Context, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL_UPDATE, "Updates",
            NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, ID_NOTIFY, Intent(ctx, HomeActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL_UPDATE)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("Famruf-Update")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID_NOTIFY, n) }
    }

    internal fun notifyConfirm(ctx: Context, confirm: Intent) {
        pendingConfirm = confirm
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if ((screenOpen || Settings.canDrawOverlays(ctx)) && busy.get() == 0) {
            runCatching { ctx.startActivity(confirm) }
                .onFailure { DiagLog.w("Installer screen could not be opened directly: ${it.message}") }
        }
        // Always also a visible notification: opening directly is often blocked from the background.
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL_UPDATE, "Updates",
            NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, ID_NOTIFY, confirm,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL_UPDATE)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("Neue Famruf-Version bereit")
            .setContentText("Tippen, dann „Installieren“ (nur dieses eine Mal)")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID_NOTIFY, n) }
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val vc = inputData.getInt("versionCode", 0)
        val vn = inputData.getString("versionName") ?: "?"
        val url = inputData.getString("url") ?: return@withContext Result.failure()
        val tag = inputData.getString("tag")
        if (vc <= BuildConfig.VERSION_CODE) return@withContext Result.success()
        if (Updater.busy.get() > 0) {
            DiagLog.i("Update $vn waits: a call or alarm is open")
            Updater.setState(applicationContext, vc, "Update $vn: wartet, bis der Anruf vorbei ist")
            return@withContext Result.retry()
        }
        val dir = File(applicationContext.cacheDir, "update").apply { mkdirs() }
        val blob = File(dir, "update.bin")
        val apk = File(dir, "update.apk")
        try {
            Updater.setState(applicationContext, vc, "Update $vn wird geladen …")
            download(url, blob) { done, total ->
                val t = if (total > 0) " von ${total / 1_000_000}" else ""
                Updater.setState(applicationContext, vc, "Update $vn wird geladen: ${done / 1_000_000}$t MB")
            }
            Updater.setState(applicationContext, vc, "Update $vn wird geprüft …")
            UpdateBlob.decrypt(blob, apk, BuildConfig.UPDATE_KEY, tag)
            blob.delete()
            @Suppress("DEPRECATION")
            val info = applicationContext.packageManager.getPackageArchiveInfo(apk.path, 0)
                ?: throw UpdateBlob.Invalid("not an APK")
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
            if (info.packageName != applicationContext.packageName || code != vc) {
                throw UpdateBlob.Invalid("APK is ${info.packageName} $code, expected $vc")
            }
            DiagLog.i("Update $vn ($vc) downloaded and verified (${apk.length() / 1_000_000} MB)")
            if (Updater.busy.get() > 0) return@withContext Result.retry()
            Updater.setState(applicationContext, vc, "Update $vn wird installiert …")
            Updater.install(applicationContext, apk)
            Result.success()
        } catch (e: UpdateBlob.Invalid) {
            DiagLog.e("Update $vn rejected: ${e.message}")
            Updater.setState(applicationContext, vc, "Update $vn abgelehnt: ${e.message}")
            Events.report(applicationContext, "update-rejected", "Update $vn abgelehnt (Datei fehlerhaft)", detail = e.message ?: "")
            blob.delete(); apk.delete()
            Result.failure()
        } catch (e: Exception) {
            DiagLog.e("Update $vn failed (will retry)", e)
            Updater.setState(applicationContext, vc, "Update $vn: Laden fehlgeschlagen, neuer Versuch folgt")
            if (runAttemptCount < 5) Result.retry() else {
                Events.report(applicationContext, "update-download", "Update $vn konnte nicht geladen werden",
                    detail = "${e.javaClass.simpleName}: ${e.message}")
                Result.failure()
            }
        }
    }

    private fun download(url: String, to: File, progress: (Long, Long) -> Unit) {
        var u = URL(url)
        repeat(5) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
            }
            when (c.responseCode) {
                in 300..399 -> { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
                200 -> {
                    val total = c.contentLengthLong
                    var done = 0L
                    var shown = 0L
                    c.inputStream.use { i -> to.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            if (done - shown >= 2_000_000) { shown = done; progress(done, total) }
                        }
                    } }
                    return
                }
                else -> throw java.io.IOException("HTTP ${c.responseCode}")
            }
        }
        throw java.io.IOException("too many redirects")
    }
}

/** Result of the package installer session. */
class UpdateStatusReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                DiagLog.i("Update needs one confirmation on the phone (first self-update)")
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                val p = ctx.getSharedPreferences("famruf", Context.MODE_PRIVATE)
                Updater.setState(ctx, p.getInt("update_state_vc", 0),
                    "Neue Version geladen: bitte „Jetzt installieren“ tippen (nur dieses eine Mal)",
                    needsConfirm = true)
                Updater.notifyConfirm(ctx, confirm)
                Events.report(ctx, "update-confirm", "Update wartet am Omatelefon auf eine Bestätigung (Tippen)")
                // Family phones see that the Omatelefon waits for a tap.
                Thread { runCatching { CheckIn.send(ctx, "update-confirm") } }.start()
            }
            PackageInstaller.STATUS_SUCCESS -> DiagLog.i("Update installed")
            else -> {
                // Details only in the log; the screen gets a plain sentence.
                DiagLog.e("Update not installed: status $status $msg")
                val text = if (status == PackageInstaller.STATUS_FAILURE_STORAGE)
                    "Update nicht möglich: zu wenig Speicherplatz. Bitte Platz schaffen und unten tippen."
                else "Automatische Installation nicht möglich. Bitte unten auf „Jetzt installieren“ tippen."
                val p = ctx.getSharedPreferences("famruf", Context.MODE_PRIVATE)
                Updater.setState(ctx, p.getInt("update_state_vc", 0), text, needsConfirm = true)
                Updater.notifyTapNeeded(ctx, text)
                Events.report(ctx, "update-failed",
                    "Update konnte nicht automatisch installiert werden; bitte am Omatelefon „Jetzt installieren“ tippen",
                    detail = "status $status ${msg ?: ""}")
                // Family phones see it at once.
                Thread { runCatching { CheckIn.send(ctx, "update-failed") } }.start()
            }
        }
    }
}
