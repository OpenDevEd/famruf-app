package net.famruf.main

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.firebase.messaging.FirebaseMessaging
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.famruf.main.databinding.ActivityMainBinding

/**
 * Step 0 test screen: choose the role of this phone, set the pairing code,
 * check every permission and setting the auto-answer depends on, call, and
 * read the diagnostic log. Not the final care-app UI.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_BASICS = 10
        private const val REQ_CALL_MIC = 11
        private const val REQ_LOCATION = 20
        private const val REQ_ACTIVITY = 22
    }

    private lateinit var binding: ActivityMainBinding
    private val logListener: () -> Unit = { runOnUiThread { refreshLog() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.version.text = "Version ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        binding.pairing.setText(Config.pairing(this))
        when (Config.role(this)) {
            Config.Role.CALLEE -> binding.roleCallee.isChecked = true
            Config.Role.CALLER -> binding.roleCaller.isChecked = true
            Config.Role.NONE -> Unit
        }
        binding.role.setOnCheckedChangeListener { _, id ->
            val role = if (id == R.id.roleCaller) Config.Role.CALLER else Config.Role.CALLEE
            Config.setRole(this, role)
            DiagLog.i("Role set to $role")
            subscribe()
            CheckIn.schedule(this)
            requestBasics()
            refresh()
        }
        binding.savePairing.setOnClickListener {
            val code = binding.pairing.text.toString().trim().ifEmpty { Config.DEFAULT_PAIRING }
            val oldTopics = listOf(Config.topic(this), Config.alarmTopic(this))
            Config.setPairing(this, code)
            if (Config.firebaseConfigured) oldTopics.forEach { FirebaseMessaging.getInstance().unsubscribeFromTopic(it) }
            DiagLog.i("Pairing code saved; topic ${Config.topic(this)}")
            subscribe()
            refresh()
        }
        binding.personName.setText(Config.name(this))
        binding.saveName.setOnClickListener {
            Config.setName(this, binding.personName.text.toString().trim())
            DiagLog.i("Name saved (${if (Config.name(this).isEmpty()) "empty" else "set"})")
            toast("Gespeichert")
        }
        binding.callButton.setOnClickListener { placeCall() }
        binding.fallSwitch.isChecked = Config.fallDetection(this)
        binding.fallSwitch.setOnCheckedChangeListener { _, on -> setFallDetection(on) }
        binding.fallSimulate.setOnClickListener {
            DiagLog.i("Fall simulated by hand")
            FallAlarm.askPerson(this, "simulated")
        }
        binding.selfTest.setOnClickListener { selfTest() }
        binding.checkUpdates.setOnClickListener { checkUpdates() }
        binding.clearLog.setOnClickListener { DiagLog.clear() }
        binding.updateInstall.setOnClickListener { Updater.confirmNow(this) }
        binding.locationSwitch.isChecked = Config.locationSharing(this)
        binding.locationSwitch.setOnCheckedChangeListener { _, on ->
            Config.setLocationSharing(this, on)
            DiagLog.i("Location sharing switched ${if (on) "on" else "off"} by hand")
            if (on && !Locator.hasPermission(this)) askLocation()
            refresh()
        }
        binding.activitySwitch.isChecked = Config.activitySharing(this)
        binding.activitySwitch.setOnCheckedChangeListener { _, on ->
            Config.setActivitySharing(this, on)
            DiagLog.i("Activity sharing switched ${if (on) "on" else "off"} by hand")
            if (on && !Activities.hasPermission(this)) askActivity()
            Activities.sync(this)
            refresh()
        }
        binding.locateButton.setOnClickListener {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { Locator.request(this@MainActivity) }
                        .onFailure { DiagLog.e("Location request failed", it) }.isSuccess
                }
                toast(if (ok) "Omatelefon wird gefragt …" else "Omatelefon nicht erreichbar")
                refreshLog()
            }
        }
        binding.copyPlace.setOnClickListener {
            val t = Locator.copyText(this)
            if (t == null) toast("Noch kein Standort") else {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Omatelefon", t))
                toast("Kopiert: $t")
            }
        }
        binding.showMap.setOnClickListener {
            val i = Locator.mapIntent(this)
            if (i == null) toast("Noch kein Standort") else runCatching { startActivity(i) }
                .onFailure { toast("Keine Karten-App gefunden") }
        }
        // Test for the crash recorder: long-press „Leeren“, then confirm.
        binding.clearLog.setOnLongClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Absturz testen?")
                .setMessage("Die App stürzt absichtlich ab. Beim nächsten Öffnen erscheint der Fehlerbericht; " +
                    "ein Omatelefon meldet ihn an die Familie.")
                .setPositiveButton("Abstürzen") { _, _ -> throw RuntimeException("Test crash (Famruf crash recorder)") }
                .setNegativeButton("Abbrechen", null)
                .show()
            true
        }

        subscribe()
        CheckIn.schedule(this)
        if (Config.role(this) == Config.Role.CALLER) lifecycleScope.launch(Dispatchers.IO) {
            runCatching { Members.sendIfNewVersion(this@MainActivity) }.onFailure { DiagLog.w("Family report failed: ${it.message}") }
        }
        if (Config.role(this) == Config.Role.CALLEE && Config.fallDetection(this) && !FallService.running) {
            FallService.start(this)
        }
    }

    private fun askActivity() {
        if (Build.VERSION.SDK_INT >= 29) requestPermissions(arrayOf(Activities.permission()), REQ_ACTIVITY)
    }

    /** Location: first „while using“, then „always“ (Android asks in two steps). */
    private fun askLocation() {
        if (!Locator.hasForeground(this)) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
        } else if (!Locator.hasBackground(this) && Build.VERSION.SDK_INT >= 29) {
            toast("Bitte „Immer zulassen“ wählen")
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_LOCATION + 1)
        }
    }

    private fun setFallDetection(on: Boolean) {
        if (on == Config.fallDetection(this) && on == FallService.running) return
        Config.setFallDetection(this, on)
        DiagLog.i("Fall detection switched ${if (on) "on" else "off"} by hand")
        if (on) FallService.start(this) else FallService.stop(this)
        binding.root.postDelayed({ refresh() }, 500)
    }

    override fun onResume() {
        super.onResume()
        DiagLog.addListener(logListener)
        Updater.screenOpen = true
        refresh()
        showCrash()
        updateJob = lifecycleScope.launch {
            while (true) { showUpdate(); kotlinx.coroutines.delay(1000) }
        }
    }

    private var updateJob: kotlinx.coroutines.Job? = null

    /** The update line under the version: what is happening, and the button when a tap is needed. */
    private fun showUpdate() {
        val st = Updater.state(this)
        binding.updateState.visibility = if (st != null) android.view.View.VISIBLE else android.view.View.GONE
        if (st != null && binding.updateState.text != st) binding.updateState.text = st
        val confirm = st != null && Updater.needsConfirm(this)
        binding.updateInstall.visibility = if (confirm) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** Once after a crash: what happened, with a button to copy the trace. */
    private fun showCrash() {
        val c = CrashReporter.unshown(this) ?: return
        CrashReporter.markShown(this)
        val text = "${c.time}, Version ${c.version}\n\n${c.summary}\n${c.where}\n\n" + c.trace.take(1500)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Famruf ist abgestürzt")
            .setMessage(text)
            .setPositiveButton("OK", null)
            .setNeutralButton("Kopieren") { _, _ ->
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Famruf crash",
                    "${c.time}, Version ${c.version}, Thread ${c.thread}\n${c.trace}"))
                toast("Fehlerbericht kopiert")
            }
            .show()
    }

    override fun onPause() {
        DiagLog.removeListener(logListener)
        Updater.screenOpen = false
        updateJob?.cancel()
        super.onPause()
    }

    /**
     * The callee listens on its pairing topic (calls); the caller, as B's
     * phone, listens on the alarm topic (alarms from A's phone).
     */
    private fun subscribe() {
        if (!Config.firebaseConfigured) return
        val fm = FirebaseMessaging.getInstance()
        val callee = Config.role(this) == Config.Role.CALLEE
        val (listen, ignore) = if (callee) Config.topic(this) to Config.alarmTopic(this)
            else Config.alarmTopic(this) to Config.topic(this)
        if (Config.role(this) != Config.Role.NONE) {
            fm.subscribeToTopic(listen)
                .addOnSuccessListener { DiagLog.i("Subscribed to $listen") }
                .addOnFailureListener { DiagLog.e("Subscribe to $listen failed", it) }
        }
        fm.unsubscribeFromTopic(ignore)
        if (!callee && Config.fallDetection(this)) setFallDetection(false)
    }

    /** Ask for the permissions every role needs, as soon as a role is chosen. */
    private fun requestBasics() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 31) wanted += Manifest.permission.BLUETOOTH_CONNECT
        val missing = wanted.filterNot { granted(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_BASICS)
    }

    private fun placeCall() {
        if (Config.role(this) == Config.Role.NONE) {
            toast("Bitte zuerst eine Rolle wählen")
            return
        }
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            DiagLog.i("Asking for microphone permission before calling")
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_CALL_MIC)
            return
        }
        if (!Config.fcmSendConfigured || !Config.firebaseConfigured) {
            toast("Nicht eingerichtet (Firebase)")
            return
        }
        if (Config.role(this) == Config.Role.CALLEE) {
            callFamily()
            return
        }
        val room = "step0-" + UUID.randomUUID().toString().take(8)
        val topic = Config.topic(this)
        DiagLog.i("Calling: room=$room topic=$topic")
        lifecycleScope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    FcmSender.send(topic, mapOf(
                        "type" to "call",
                        "room" to room,
                        "caller" to Build.MODEL,
                        "sent" to System.currentTimeMillis().toString(),
                    ))
                }
                DiagLog.i("Wake-up sent ($name)")
                startActivity(CallActivity.intent(this@MainActivity, room, caller = true))
            } catch (e: Exception) {
                DiagLog.e("Sending wake-up failed", e)
                toast("Senden fehlgeschlagen: ${e.message}")
            }
        }
    }

    /**
     * Omatelefon: a normal call to all family phones (like the alarm path,
     * but „Oma ruft an“, not an emergency). Rings them through silent mode;
     * whoever accepts joins, several make a group call.
     */
    private fun callFamily() {
        DiagLog.i("Calling the family")
        lifecycleScope.launch {
            val room = withContext(Dispatchers.IO) {
                runCatching { FallAlarm.sendAlarm(this@MainActivity, "call") }
                    .onFailure { DiagLog.e("Call to the family failed", it) }.getOrNull()
            }
            if (room == null) { toast("Anruf konnte nicht gesendet werden"); return@launch }
            startActivity(CallActivity.intent(this@MainActivity, room, caller = true,
                title = "Anruf an die Familie", announce = false, timeoutMs = 90_000))
        }
    }

    /**
     * Checks for a newer version of this app; on a family phone also asks the
     * Omatelefon to report its status (version, battery, fall detection) and
     * to check for updates itself.
     */
    private fun checkUpdates() {
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching { Updater.checkNow(this@MainActivity) }
                    .getOrElse { DiagLog.e("Update check failed", it); "Fehler: ${it.message}" }
            }
            var text = msg
            if (Config.role(this@MainActivity) == Config.Role.CALLER && Config.fcmSendConfigured) {
                val ok = withContext(Dispatchers.IO) {
                    val req = mapOf("type" to "status-request", "from" to Config.deviceId(this@MainActivity),
                        "sent" to System.currentTimeMillis().toString())
                    // The other family phones answer too, and this one reports itself.
                    runCatching { FcmSender.send(Config.alarmTopic(this@MainActivity), req) }
                        .onFailure { DiagLog.w("Status request to family phones failed: ${it.message}") }
                    runCatching { Members.send(this@MainActivity, "request") }
                    runCatching { FcmSender.send(Config.topic(this@MainActivity), req) }
                        .onFailure { DiagLog.e("Status request failed", it) }.isSuccess
                }
                text += if (ok) "\nOmatelefon wird gefragt …" else "\nOmatelefon nicht erreichbar"
            }
            toast(text)
        }
    }

    /** Caller sends a ping; callee checks its own setup and logs the result. */
    private fun selfTest() {
        DiagLog.i("Self-test: role=${Config.role(this)} topic=${Config.topic(this)} " +
            "livekit=${Config.livekitConfigured} firebase=${Config.firebaseConfigured} " +
            "fcmSend=${Config.fcmSendConfigured}")
        checks().forEach { DiagLog.i("  ${if (it.ok) "OK " else "NO "} ${it.label}") }
        if (Config.role(this) == Config.Role.CALLER && Config.fcmSendConfigured) {
            lifecycleScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        FcmSender.send(Config.topic(this@MainActivity), mapOf(
                            "type" to "ping", "sent" to System.currentTimeMillis().toString()))
                    }
                }.onSuccess { DiagLog.i("Ping sent; check the callee's log") }
                    .onFailure { DiagLog.e("Ping failed", it) }
            }
        }
    }

    // --- checklist ---------------------------------------------------------

    private class Check(val label: String, val ok: Boolean, val fix: (() -> Unit)? = null)

    private fun checks(): List<Check> {
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val callee = Config.role(this) == Config.Role.CALLEE
        val list = mutableListOf(
            Check("Rolle gewählt", Config.role(this) != Config.Role.NONE),
            Check("LiveKit eingerichtet (Build)", Config.livekitConfigured),
            Check("Firebase eingerichtet (Build)", Config.firebaseConfigured),
            Check("Mikrofon erlaubt", granted(Manifest.permission.RECORD_AUDIO)) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            },
        )
        if (Build.VERSION.SDK_INT >= 33) {
            list += Check("Benachrichtigungen erlaubt", nm.areNotificationsEnabled()) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
        } else {
            list += Check("Benachrichtigungen erlaubt", nm.areNotificationsEnabled()) { openAppNotificationSettings() }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            list += Check("Bluetooth (Headset) erlaubt", granted(Manifest.permission.BLUETOOTH_CONNECT)) {
                requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 3)
            }
        }
        list += Check(
            "Vollbild-Benachrichtigung erlaubt",
            Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
        ) {
            if (Build.VERSION.SDK_INT >= 34) startSettings(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))
            )
        }
        if (callee) {
            list += Check("Anrufkanal laut (Wichtigkeit hoch)",
                (nm.getNotificationChannel(CallNotifier.CHANNEL_ID)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH
            ) { openAppNotificationSettings() }
        }
        list += Check("Alarmkanal (Wichtigkeit hoch)",
            (nm.getNotificationChannel(FallAlarm.CHANNEL_ALERT)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH
        ) { openAppNotificationSettings() }
        list += Check("Über anderen Apps einblenden (optional)", Settings.canDrawOverlays(this)) {
            startSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        list += Check("Akku-Optimierung aus", pm.isIgnoringBatteryOptimizations(packageName)) {
            @SuppressLint("BatteryLife")
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            startSettings(i)
        }
        list += Check("Updates installieren erlaubt", Updater.canInstall(this)) {
            startSettings(Updater.installSettings(this))
        }
        if (callee && Config.fallDetection(this)) {
            list += Check("Sturzerkennung läuft", FallService.running) { FallService.start(this) }
        }
        if (callee && Config.locationSharing(this)) {
            list += Check("Standort erlaubt („Immer zulassen“)", Locator.hasPermission(this)) { askLocation() }
            list += Check("Standort auf dem Telefon eingeschaltet", Locator.enabled(this)) {
                startSettings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
        }
        if (callee && Config.activitySharing(this)) {
            list += Check("Aktivität erlaubt („Körperliche Aktivität“)", Activities.hasPermission(this)) { askActivity() }
        }
        return list
    }

    private fun refresh() {
        val callee = Config.role(this) == Config.Role.CALLEE
        binding.callButton.isEnabled = Config.role(this) != Config.Role.NONE
        binding.callButton.alpha = if (binding.callButton.isEnabled) 1f else 0.4f
        binding.callButton.text = if (callee) "Familie anrufen" else getString(R.string.call)
        binding.fallBox.visibility = if (callee) android.view.View.VISIBLE else android.view.View.GONE
        if (binding.fallSwitch.isChecked != Config.fallDetection(this)) binding.fallSwitch.isChecked = Config.fallDetection(this)

        val box = binding.checklist
        box.removeAllViews()
        for (c in checks()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = (if (c.ok) "●  " else "○  ") + c.label
                setTextColor(if (c.ok) Color.rgb(27, 94, 32) else Color.rgb(183, 28, 28))
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (!c.ok && c.fix != null) {
                row.addView(Button(this).apply {
                    text = "Ändern"
                    setOnClickListener { c.fix.invoke() }
                })
            }
            box.addView(row)
        }
        if (callee) {
            box.addView(TextView(this).apply {
                text = "Außerdem von Hand prüfen: Hersteller-Einstellungen für Hintergrund/Autostart " +
                    "(z. B. Samsung: nicht in „Schlafende Apps“), Bildschirmsperre beliebig."
                textSize = 13f
            })
        }
        refreshLog()
    }

    private fun refreshLog() {
        binding.log.text = DiagLog.tail()
        val family = Config.role(this) == Config.Role.CALLER
        binding.omaStatus.visibility = if (family) android.view.View.VISIBLE else android.view.View.GONE
        if (family) binding.omaStatus.text = PhoneStatus.shown(this) +
            Events.recent(this).let { if (it.isEmpty()) "" else "\n\n$it" } +
            "\n\n" + Members.shown(this)
        binding.locateBox.visibility = if (family) android.view.View.VISIBLE else android.view.View.GONE
        if (family) binding.locationInfo.text = Locator.shown(this)
        val callee = Config.role(this) == Config.Role.CALLEE
        binding.locationBox.visibility = if (callee) android.view.View.VISIBLE else android.view.View.GONE
        val act = if (callee && Config.activitySharing(this)) Activities.line(Activities.fields(this)) else null
        binding.activityInfo.visibility = if (act != null) android.view.View.VISIBLE else android.view.View.GONE
        binding.activityInfo.text = act?.let { "Jetzt erkannt: ${it.removePrefix("Aktivität: ")}" } ?: ""
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissions.forEachIndexed { i, p ->
            DiagLog.i("Permission ${p.substringAfterLast('.')}: " +
                if (grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED) "granted" else "denied")
        }
        refresh()
        if (requestCode == REQ_ACTIVITY) Activities.sync(this)
        if (requestCode == REQ_LOCATION && Locator.hasForeground(this) && !Locator.hasBackground(this)) askLocation()
        if (requestCode == REQ_CALL_MIC) {
            if (granted(Manifest.permission.RECORD_AUDIO)) placeCall()
            else toast("Ohne Mikrofon kein Anruf")
        }
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun openAppNotificationSettings() = startSettings(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    )

    private fun startSettings(i: Intent) {
        runCatching { startActivity(i) }.onFailure {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
