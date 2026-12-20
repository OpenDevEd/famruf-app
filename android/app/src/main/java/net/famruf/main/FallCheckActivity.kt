package net.famruf.main

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.famruf.main.databinding.ActivityAlertBinding

/**
 * A's phone after a detected fall: asks „Alles in Ordnung?" on screen and
 * aloud (ringtone, vibration, speech through silent mode) with a countdown.
 * „Mir geht es gut" cancels; no answer, or „Hilfe rufen", sends the alarm
 * to B and joins the call with the microphone open.
 */
class FallCheckActivity : AppCompatActivity() {

    companion object {
        const val COUNTDOWN_S = 30
    }

    private lateinit var binding: ActivityAlertBinding
    private var announcer: Announcer? = null
    private var loop: Job? = null
    private var done = false
    private var reason = "fall"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updater.busy.incrementAndGet()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityAlertBinding.inflate(layoutInflater)
        setContentView(binding.root)
        reason = intent.getStringExtra("reason") ?: "fall"
        FallAlarm.cancelNotifications(this)

        binding.title.text = getString(R.string.fall_question)
        binding.text.text = if (reason == "simulated") "Test: Sturz simuliert" else
            "Das Telefon hat einen Sturz bemerkt.\nBildschirm berühren: Familie wird angerufen."
        binding.primary.visibility = android.view.View.GONE
        binding.slideOk.visibility = android.view.View.VISIBLE
        binding.slideOk.label = getString(R.string.fall_ok)
        binding.slideOk.onSlid = { cancelled() }
        binding.secondary.text = getString(R.string.fall_help)
        binding.secondary.setOnClickListener { raise("help pressed") }
        DiagLog.i("Fall check shown (reason=$reason), countdown $COUNTDOWN_S s")

        val a = Announcer(this).also { announcer = it }
        loop = lifecycleScope.launch {
            while (isActive) a.announce("Bist du okay?", 3000)
        }
        lifecycleScope.launch {
            val start = SystemClock.elapsedRealtime()
            while (!done) {
                val left = COUNTDOWN_S - (SystemClock.elapsedRealtime() - start) / 1000
                if (left <= 0) { raise("no answer within $COUNTDOWN_S s"); break }
                binding.countdown.text = left.toString()
                delay(250)
            }
        }
    }

    /**
     * Any touch on the screen outside the slide-up control calls the family
     * at once (decided 20 Dec): somebody who touches the phone after a fall
     * gets help without having to find a button. Only sliding „Mir geht es
     * gut" all the way up cancels.
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (!done && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val r = android.graphics.Rect()
            val onSlider = binding.slideOk.visibility == android.view.View.VISIBLE &&
                binding.slideOk.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt())
            if (!onSlider) {
                raise("screen touched")
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun stopSound() {
        loop?.cancel()
        announcer?.release()
        announcer = null
    }

    private fun cancelled() {
        if (done) return
        done = true
        stopSound()
        DiagLog.i("Fall check: person answered „Mir geht es gut“: no alarm")
        finish()
    }

    private fun raise(why: String) {
        if (done) return
        done = true
        stopSound()
        DiagLog.w("Fall check: $why: raising the alarm")
        binding.title.text = "Hilfe wird gerufen"
        binding.text.text = "Die Familie wird benachrichtigt …"
        binding.countdown.text = ""
        binding.slideOk.isEnabled = false
        binding.slideOk.visibility = android.view.View.GONE
        binding.secondary.isEnabled = false
        lifecycleScope.launch {
            var room: String? = null
            for (attempt in 1..3) {
                room = runCatching { withContext(Dispatchers.IO) { FallAlarm.sendAlarm(this@FallCheckActivity, reason) } }
                    .onFailure { DiagLog.e("Alarm send failed (attempt $attempt)", it) }
                    .getOrNull()
                if (room != null) break
                delay(5000)
            }
            if (room == null) {
                binding.text.text = "Alarm konnte nicht gesendet werden.\nBitte rufen Sie selbst an."
                return@launch
            }
            startActivity(CallActivity.intent(
                this@FallCheckActivity, room, caller = true,
                title = "Hilfe wird gerufen", announce = false, timeoutMs = 180_000,
            ))
            finish()
        }
    }

    override fun onDestroy() {
        stopSound()
        if (!done) DiagLog.w("Fall check screen closed without an answer")
        Updater.busy.decrementAndGet()
        super.onDestroy()
    }
}
