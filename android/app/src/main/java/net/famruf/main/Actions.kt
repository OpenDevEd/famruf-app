package net.famruf.main

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.firebase.messaging.FirebaseMessaging
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the home screens and „Einrichtung & Tests“ both do (0.0.30). */
object Actions {
    const val REQ_CALL_MIC = 11

    /**
     * The callee listens on its pairing topic (calls); the caller, as B's
     * phone, listens on the alarm topic (alarms from A's phone).
     */
    fun subscribe(a: AppCompatActivity) {
        if (!Config.firebaseConfigured) return
        val fm = FirebaseMessaging.getInstance()
        val callee = Config.role(a) == Config.Role.CALLEE
        val (listen, ignore) = if (callee) Config.topic(a) to Config.alarmTopic(a)
            else Config.alarmTopic(a) to Config.topic(a)
        if (Config.role(a) != Config.Role.NONE) {
            fm.subscribeToTopic(listen)
                .addOnSuccessListener { DiagLog.i("Subscribed to $listen") }
                .addOnFailureListener { DiagLog.e("Subscribe to $listen failed", it) }
        }
        fm.unsubscribeFromTopic(ignore)
    }

    /** At every start of a screen: topics, workers, fall detection, the family-phone report. */
    fun startup(a: AppCompatActivity) {
        subscribe(a)
        CheckIn.schedule(a)
        if (Config.role(a) == Config.Role.CALLEE && Config.fallDetection(a) && !FallService.running) FallService.start(a)
        if (Config.role(a) == Config.Role.CALLER) a.lifecycleScope.launch(Dispatchers.IO) {
            runCatching { Members.sendIfDue(a) }.onFailure { DiagLog.w("Family report failed: ${it.message}") }
        }
    }

    /** Family phone: call the Omatelefon. Omatelefon: call all family phones. */
    fun call(a: AppCompatActivity) {
        if (Config.role(a) == Config.Role.NONE) { toast(a, "Bitte zuerst eine Rolle wählen"); return }
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            DiagLog.i("Asking for microphone permission before calling")
            a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_CALL_MIC)
            return
        }
        if (!Config.fcmSendConfigured || !Config.firebaseConfigured) { toast(a, "Nicht eingerichtet (Firebase)"); return }
        if (Config.role(a) == Config.Role.CALLEE) { alarm(a, "call"); return }
        val room = "step0-" + UUID.randomUUID().toString().take(8)
        val topic = Config.topic(a)
        DiagLog.i("Calling: room=$room topic=$topic")
        a.lifecycleScope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    FcmSender.send(topic, mapOf("type" to "call", "room" to room, "caller" to Build.MODEL,
                        "sent" to System.currentTimeMillis().toString()))
                }
                DiagLog.i("Wake-up sent ($name)")
                a.startActivity(CallActivity.intent(a, room, caller = true))
            } catch (e: Exception) {
                DiagLog.e("Sending wake-up failed", e)
                toast(a, "Senden fehlgeschlagen: ${e.message}")
            }
        }
    }

    /**
     * Omatelefon: ring all family phones. [reason] "call": a normal call
     * („Oma ruft an“); "help": the help button, an alarm.
     */
    fun alarm(a: AppCompatActivity, reason: String) {
        val help = reason != "call"
        DiagLog.i(if (help) "Help button: alarm to the family" else "Calling the family")
        a.lifecycleScope.launch {
            var room: String? = null
            for (attempt in 1..(if (help) 3 else 1)) {
                room = withContext(Dispatchers.IO) {
                    runCatching { FallAlarm.sendAlarm(a, reason) }
                        .onFailure { DiagLog.e("Alarm/call to the family failed", it) }.getOrNull()
                }
                if (room != null) break
                kotlinx.coroutines.delay(3000)
            }
            if (room == null) {
                toast(a, if (help) "Hilfe konnte nicht gerufen werden. Bitte selbst anrufen (112)."
                    else "Anruf konnte nicht gesendet werden")
                return@launch
            }
            a.startActivity(if (help) CallActivity.intent(a, room, caller = true, title = "Hilfe wird gerufen",
                    announce = false, timeoutMs = 180_000)
                else CallActivity.intent(a, room, caller = true, title = "Anruf an die Familie",
                    announce = false, timeoutMs = 90_000))
        }
    }

    /** This phone's update check; on a family phone also asks the Omatelefon and the other family phones. */
    /** Checks for updates; the result goes to [onResult] (shown on the page), or a toast without one. */
    fun checkUpdates(a: AppCompatActivity, onResult: ((String) -> Unit)? = null) {
        onResult?.invoke("Suche läuft …")
        a.lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching { Updater.checkNow(a) }.getOrElse { DiagLog.e("Update check failed", it); "Fehler: ${it.message}" }
            }
            var text = msg
            if (Config.role(a) == Config.Role.CALLER && Config.fcmSendConfigured) {
                val ok = withContext(Dispatchers.IO) {
                    val req = mapOf("type" to "status-request", "asker" to Config.deviceId(a),
                        "sent" to System.currentTimeMillis().toString())
                    // The other family phones answer too, and this one reports itself.
                    runCatching { FcmSender.send(Config.alarmTopic(a), req) }
                        .onFailure { DiagLog.w("Status request to family phones failed: ${it.message}") }
                    runCatching { Members.send(a, "request") }
                    runCatching { FcmSender.send(Config.topic(a), req) }
                        .onFailure { DiagLog.e("Status request failed", it) }.isSuccess
                }
                text += if (ok) "\nOmatelefon wird gefragt …" else "\nOmatelefon nicht erreichbar"
            }
            if (onResult != null) onResult(text) else toast(a, text)
        }
    }

    /** Once after a crash: what happened, with a button to copy the trace. */
    fun showCrash(a: AppCompatActivity) {
        val c = CrashReporter.unshown(a) ?: return
        CrashReporter.markShown(a)
        val text = "${c.time}, Version ${c.version}\n\n${c.summary}\n${c.where}\n\n" + c.trace.take(1500)
        androidx.appcompat.app.AlertDialog.Builder(a)
            .setTitle("Famruf ist abgestürzt")
            .setMessage(text)
            .setPositiveButton("OK", null)
            .setNeutralButton("Kopieren") { _, _ ->
                a.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(
                    android.content.ClipData.newPlainText("Famruf crash", "${c.time}, Version ${c.version}, Thread ${c.thread}\n${c.trace}"))
                toast(a, "Fehlerbericht kopiert")
            }
            .show()
    }

    fun toast(a: AppCompatActivity, text: String) = Toast.makeText(a, text, Toast.LENGTH_LONG).show()
}
