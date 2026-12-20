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

        /** What the voice says: „Notfallanruf! Oma ist gestürzt.“ */
        fun spoken(reason: String, name: String): String {
            val who = name.trim().ifEmpty { "Jemand" }
            val what = if (reason == "fall" || reason == "simulated") "$who ist gestürzt." else "$who braucht Hilfe."
            return (if (reason == "simulated") "Test. " else "") + "Notfallanruf! " + what
        }

        fun reasonText(reason: String) = when (reason) {
            "fall" -> "Möglicher Sturz, keine Antwort"
            "simulated" -> "Test: simulierter Sturz"
            else -> "Hilferuf"
        }
    }

    private lateinit var binding: ActivityAlertBinding
    private var announcer: Announcer? = null
    private var loop: Job? = null
    private var room = ""
    private var receivedAt = 0L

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

        binding.title.text = getString(R.string.alarm_title)
        binding.text.text = "$sentence\n(${reasonText(reason)}, $from)"
        binding.primary.text = getString(R.string.alarm_accept)
        binding.secondary.text = getString(R.string.alarm_silence)
        binding.primary.setOnClickListener { accept() }
        binding.secondary.setOnClickListener { silence("silenced") }
        DiagLog.w("ALARM shown: reason=$reason from=$from room=$room")

        val a = Announcer(this).also { announcer = it }
        loop = lifecycleScope.launch {
            while (isActive) a.announce(sentence, 6000)
        }
        lifecycleScope.launch {
            delay(RING_LIMIT_MS)
            silence("rang ${RING_LIMIT_MS / 60_000} min without answer")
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
            title = "Alarm", announce = false, timeoutMs = 60_000))
        finish()
    }

    override fun onDestroy() {
        silence("screen closed")
        Updater.busy.decrementAndGet()
        super.onDestroy()
    }
}
