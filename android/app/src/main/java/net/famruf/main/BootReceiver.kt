package net.famruf.main

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts fall detection after a reboot or an app update, if it was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            DiagLog.i("App updated: now ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        }
        if (Config.role(ctx) == Config.Role.CALLEE && Config.fallDetection(ctx)) {
            DiagLog.i("Restarting fall detection after ${intent.action?.substringAfterLast('.')}")
            runCatching { FallService.start(ctx) }.onFailure { DiagLog.e("Fall detection restart failed", it) }
        }
        CheckIn.schedule(ctx)
        if (Config.role(ctx) == Config.Role.CALLER && intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val pending = goAsync()
            Thread {
                runCatching { Members.sendIfNewVersion(ctx) }.onFailure { DiagLog.w("Family report failed: ${it.message}") }
                pending.finish()
            }.start()
        }
        if (Config.role(ctx) == Config.Role.CALLEE) {
            // After fall detection has started, so the report says „an“.
            val pending = goAsync()
            Thread {
                Thread.sleep(5000)
                runCatching { CheckIn.send(ctx, "start") }.onFailure { DiagLog.e("Check-in at start failed", it) }
                pending.finish()
            }.start()
        }
    }
}
