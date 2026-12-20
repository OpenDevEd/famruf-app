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

    fun onMessage(ctx: Context, data: Map<String, String>) {
        val vc = data["versionCode"]?.toIntOrNull() ?: return
        if (vc <= BuildConfig.VERSION_CODE) {
            DiagLog.i("Update ${data["versionName"]} ($vc) announced: already up to date")
            return
        }
        if (!configured) { DiagLog.w("Update announced, but this build has no update key"); return }
        DiagLog.i("Update ${data["versionName"]} ($vc) announced: downloading in the background")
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
        return "Neue Version $vn wird geladen"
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

    internal fun notifyConfirm(ctx: Context, confirm: Intent) {
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Settings.canDrawOverlays(ctx) && busy.get() == 0) {
            runCatching { ctx.startActivity(confirm); return }
        }
        val pi = PendingIntent.getActivity(ctx, ID_NOTIFY, confirm,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, FallAlarm.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("Neue Version bereit")
            .setContentText("Tippen, um sie zu installieren")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID_NOTIFY, n)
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
            return@withContext Result.retry()
        }
        val dir = File(applicationContext.cacheDir, "update").apply { mkdirs() }
        val blob = File(dir, "update.bin")
        val apk = File(dir, "update.apk")
        try {
            download(url, blob)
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
            Updater.install(applicationContext, apk)
            Result.success()
        } catch (e: UpdateBlob.Invalid) {
            DiagLog.e("Update $vn rejected: ${e.message}")
            blob.delete(); apk.delete()
            Result.failure()
        } catch (e: Exception) {
            DiagLog.e("Update $vn failed (will retry)", e)
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    private fun download(url: String, to: File) {
        var u = URL(url)
        repeat(5) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
            }
            when (c.responseCode) {
                in 300..399 -> { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
                200 -> { c.inputStream.use { i -> to.outputStream().use { i.copyTo(it) } }; return }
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
                Updater.notifyConfirm(ctx, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> DiagLog.i("Update installed")
            else -> DiagLog.e("Update not installed: status $status $msg")
        }
    }
}
