package net.famruf.main

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.famruf.main.databinding.ActivityAlertBinding

/**
 * B's phone: an alarm from A's phone. Rings at full volume and vibrates,
 * also in silent mode (alarm stream), until B accepts or silences it; then
 * B joins the call room. Not answered by itself: B decides.
 */
class AlarmActivity : AppCompatActivity() {

    companion object {
        private const val RING_LIMIT_MS = 5 * 60_000L

        fun intent(ctx: Context, room: String, reason: String, from: String, name: String) =
            Intent(ctx, AlarmActivity::class.java)
                .putExtra("room", room).putExtra("reason", reason).putExtra("from", from)
                .putExtra("name", name)

        private const val CALL_RING_LIMIT_MS = 90_000L

        /** A normal call from the Omatelefon, not an emergency. */
        fun isCall(reason: String) = reason == "call"

        /** What the voice says: „Notfallanruf! Oma ist gestürzt.“ or „Oma ruft an.“ */
        fun spoken(reason: String, name: String): String {
            if (isCall(reason)) return "${name.trim().ifEmpty { "Das Omatelefon" }} ruft an."
            val who = name.trim().ifEmpty { "Jemand" }
            val what = if (reason == "fall" || reason == "simulated") "$who ist gestürzt." else "$who braucht Hilfe."
            return (if (reason == "simulated") "Test. " else "") + "Notfallanruf! " + what
        }

        fun reasonText(reason: String) = when (reason) {
            "fall" -> "Möglicher Sturz, keine Antwort"
            "simulated" -> "Test: simulierter Sturz"
            "call" -> "Anruf"
            else -> "Hilferuf"
        }
    }

    private lateinit var binding: ActivityAlertBinding
    private var announcer: Announcer? = null
    private var loop: Job? = null
    private var room = ""
    private var receivedAt = 0L
    private var callMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updater.busy.incrementAndGet()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityAlertBinding.inflate(layoutInflater)
        setContentView(binding.root)
        room = intent.getStringExtra("room") ?: run { finish(); return }
        val reason = intent.getStringExtra("reason") ?: "?"
        val from = intent.getStringExtra("from") ?: "?"
        val name = intent.getStringExtra("name") ?: ""
        val sentence = spoken(reason, name)
        receivedAt = SystemClock.elapsedRealtime()
        FallAlarm.cancelNotifications(this)

        val call = isCall(reason)
        if (call) binding.root.setBackgroundColor(android.graphics.Color.rgb(16, 42, 18))
        binding.title.text = if (call) "Anruf" else getString(R.string.alarm_title)
        binding.text.text = if (call) "$sentence\n($from)" else "$sentence\n(${reasonText(reason)}, $from)"
        binding.primary.text = getString(R.string.alarm_accept)
        binding.secondary.text = getString(R.string.alarm_silence)
        binding.primary.setOnClickListener { accept() }
        binding.secondary.setOnClickListener { silence("silenced") }
        DiagLog.w("${if (call) "CALL" else "ALARM"} shown: reason=$reason from=$from room=$room")
        callMode = call

        val a = Announcer(this).also { announcer = it }
        loop = lifecycleScope.launch {
            while (isActive) a.announce(sentence, 6000)
        }
        val limit = if (call) CALL_RING_LIMIT_MS else RING_LIMIT_MS
        lifecycleScope.launch {
            delay(limit)
            silence("rang ${limit / 1000} s without answer")
            if (call) finish()
        }
    }

    private fun silence(why: String) {
        if (loop?.isActive == true) DiagLog.i("Alarm sound stopped: $why")
        loop?.cancel()
        announcer?.release()
        announcer = null
    }

    private fun accept() {
        silence("accepted")
        DiagLog.i("Alarm accepted after ${(SystemClock.elapsedRealtime() - receivedAt) / 1000} s")
        startActivity(CallActivity.intent(this, room, caller = false,
            title = if (callMode) "Anruf" else "Alarm", announce = false, timeoutMs = 60_000))
        finish()
    }

    override fun onDestroy() {
        silence("screen closed")
        Updater.busy.decrementAndGet()
        super.onDestroy()
    }
}
