package net.famruf.main

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.LiveKit
import io.livekit.android.RoomOptions
import io.livekit.android.e2ee.E2EEOptions
import io.livekit.android.e2ee.E2EEState
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.famruf.main.databinding.ActivityCallBinding

/**
 * The call screen, for both roles. On the callee it is opened by the
 * incoming-call notification and connects **without any touch**: no answer
 * button, only „Auflegen". Audio only in step 0.
 */
class CallActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ROOM = "room"
        private const val EXTRA_CALLER = "caller"
        private const val EXTRA_FROM = "from"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ANNOUNCE = "announce"
        private const val EXTRA_TIMEOUT = "timeout"
        private const val RING_TIMEOUT_MS = 45_000L

        /**
         * [announce]: play the announcement before opening the microphone
         * (default: on the callee, which connects untouched).
         */
        fun intent(
            ctx: Context, room: String, caller: Boolean, from: String = "",
            title: String? = null, announce: Boolean = !caller, timeoutMs: Long = RING_TIMEOUT_MS,
        ) =
            Intent(ctx, CallActivity::class.java)
                .putExtra(EXTRA_ROOM, room)
                .putExtra(EXTRA_CALLER, caller)
                .putExtra(EXTRA_FROM, from)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_ANNOUNCE, announce)
                .putExtra(EXTRA_TIMEOUT, timeoutMs)
    }

    private lateinit var binding: ActivityCallBinding
    private var room: Room? = null
    private var roomName: String = ""
    private var isCaller = false
    private var startedAt = 0L
    private var connectedAt = 0L
    private var timerJob: Job? = null
    private var finished = false
    private var micProblem: String? = null
    private var announcer: Announcer? = null
    private var ringTimeoutMs = RING_TIMEOUT_MS

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updater.busy.incrementAndGet()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityCallBinding.inflate(layoutInflater)
        setContentView(binding.root)
        volumeControlStream = AudioManager.STREAM_VOICE_CALL

        roomName = intent.getStringExtra(EXTRA_ROOM) ?: run { finish(); return }
        isCaller = intent.getBooleanExtra(EXTRA_CALLER, false)
        startedAt = SystemClock.elapsedRealtime()
        CallNotifier.cancel(this)

        ringTimeoutMs = intent.getLongExtra(EXTRA_TIMEOUT, RING_TIMEOUT_MS)
        binding.title.text = intent.getStringExtra(EXTRA_TITLE)
            ?: if (isCaller) "Anruf" else getString(R.string.incoming_call)
        binding.hangUp.setOnClickListener {
            DiagLog.i("Hang-up pressed")
            endCall("hung up here")
        }
        DiagLog.i("Call screen opened: role=${if (isCaller) "caller" else "callee"} room=$roomName")
        if (intent.getBooleanExtra(EXTRA_ANNOUNCE, !isCaller)) announcer = Announcer(this)
        startTimer()
        connect()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        DiagLog.i("Call screen re-opened (already in a call for room $roomName)")
    }

    private fun connect() {
        if (!Config.livekitConfigured) {
            status("Nicht eingerichtet (LiveKit)")
            DiagLog.e("LiveKit not configured in this build")
            return
        }
        val identity = (if (isCaller) "caller-" else "callee-") + android.os.Build.MODEL.replace(' ', '_')
        // End-to-end encryption (testing, 22 Dec): every phone has the same
        // shared key, so LiveKit's server forwards only encrypted frames.
        // Phones without the key hear nothing.
        val key = BuildConfig.E2EE_KEY
        // E2EEOptions creates a native key provider: WebRTC's library must be
        // loaded first (0.0.18/0.0.19 crashed here: UnsatisfiedLinkError).
        var e2ee = key.isNotEmpty()
        val newRoom = if (e2ee) runCatching {
            LiveKit.init(applicationContext)
            LiveKit.create(applicationContext, RoomOptions(e2eeOptions = E2EEOptions(sharedKey = key)))
        }.getOrElse {
            DiagLog.e("E2EE could not be set up; call continues without it", it)
            e2ee = false
            LiveKit.create(applicationContext)
        } else LiveKit.create(applicationContext)
        DiagLog.i(when {
            e2ee -> "E2EE on (shared key)"
            key.isNotEmpty() -> "E2EE off: setup failed"
            else -> "E2EE off: no key in this build"
        })
        showEncryption(if (e2ee) null else false)
        room = newRoom
        (newRoom.audioHandler as? AudioSwitchHandler)?.preferredDeviceList = listOf(
            AudioDevice.BluetoothHeadset::class.java,
            AudioDevice.WiredHeadset::class.java,
            AudioDevice.Speakerphone::class.java,
            AudioDevice.Earpiece::class.java,
        )

        lifecycleScope.launch {
            newRoom.events.collect { event ->
                when (event) {
                    is RoomEvent.ParticipantConnected -> {
                        DiagLog.i("Remote joined: ${event.participant.identity?.value}")
                        showParticipants(newRoom)
                        markConnected()
                    }
                    is RoomEvent.ParticipantDisconnected -> {
                        DiagLog.i("Remote left: ${event.participant.identity?.value}")
                        showParticipants(newRoom)
                        if (newRoom.remoteParticipants.isEmpty()) endCall("other side hung up")
                    }
                    is RoomEvent.TrackE2EEStateEvent -> {
                        val who = if (event.participant == newRoom.localParticipant) "own" else "remote"
                        DiagLog.i("E2EE $who ${event.track.kind}: ${event.state}")
                        when (event.state) {
                            E2EEState.OK, E2EEState.KEY_RATCHETED -> if (who == "remote") showEncryption(true)
                            E2EEState.MISSING_KEY, E2EEState.DECRYPTION_FAILED,
                            E2EEState.ENCRYPTION_FAILED, E2EEState.INTERNAL_ERROR -> {
                                encryptionProblem = true
                                binding.encryption.text = "⚠ Verschlüsselung: Fehler (${event.state})"
                            }
                            else -> Unit
                        }
                    }
                    is RoomEvent.Reconnecting -> { DiagLog.w("Reconnecting"); status("Verbindung wird wiederhergestellt …") }
                    is RoomEvent.Reconnected -> { DiagLog.i("Reconnected"); status("Verbunden") }
                    is RoomEvent.Disconnected -> {
                        DiagLog.i("Disconnected: reason=${event.reason} error=${event.error?.message}")
                        endCall("disconnected")
                    }
                    else -> Unit
                }
            }
        }

        // Callee: the announcement plays while the room is joined in parallel;
        // the microphone opens only after it has finished.
        val announced = announcer?.let { a ->
            lifecycleScope.launch {
                status("Anruf wird verbunden …")
                a.announce("Anruf. Verbindung wird hergestellt.")
            }
        }

        lifecycleScope.launch {
            try {
                val token = withContext(Dispatchers.Default) {
                    Jwt.livekitToken(identity, roomName, name = Config.name(this@CallActivity).ifEmpty { android.os.Build.MODEL })
                }
                val t0 = SystemClock.elapsedRealtime()
                newRoom.connect(BuildConfig.LIVEKIT_URL, token)
                DiagLog.i("Joined room in ${SystemClock.elapsedRealtime() - t0} ms " +
                    "(${SystemClock.elapsedRealtime() - startedAt} ms after screen opened)")
                announced?.join()
                DiagLog.i("Opening microphone ${SystemClock.elapsedRealtime() - startedAt} ms after screen opened")
                enableMicrophone(newRoom)
                showParticipants(newRoom)
                maxVolume()
                if (newRoom.remoteParticipants.isNotEmpty()) markConnected()
                else status(if (isCaller) "Es klingelt …" else "Warte auf Anrufer …")
                waitForOtherSide()
            } catch (e: Exception) {
                DiagLog.e("Connect failed", e)
                status("Verbindung fehlgeschlagen:\n${e.javaClass.simpleName}: ${e.message?.take(120)}")
                delay(4000)
                endCall("connect failed")
            }
        }
    }

    /** A missing microphone must not end the call: the wake-up test still counts. */
    private suspend fun enableMicrophone(r: Room) {
        val granted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            DiagLog.e("Microphone permission missing: joined without microphone")
            micProblem = "Mikrofon nicht erlaubt – nur Hören"
            return
        }
        try {
            r.localParticipant.setMicrophoneEnabled(true)
            DiagLog.i("Microphone on; audio device: " +
                "${(r.audioHandler as? AudioSwitchHandler)?.selectedAudioDevice?.name}")
        } catch (e: Exception) {
            DiagLog.e("Microphone could not be switched on", e)
            micProblem = "Mikrofon-Fehler – nur Hören"
        }
    }

    private fun waitForOtherSide() {
        lifecycleScope.launch {
            delay(ringTimeoutMs)
            if (connectedAt == 0L && !finished) {
                DiagLog.w("No answer within ${ringTimeoutMs / 1000} s")
                status("Keine Antwort")
                delay(3000)
                endCall("no answer")
            }
        }
    }

    private fun markConnected() {
        if (connectedAt != 0L) return
        connectedAt = SystemClock.elapsedRealtime()
        DiagLog.i("CONNECTED ${connectedAt - startedAt} ms after the call screen opened")
        status("Verbunden")
    }

    private fun maxVolume() {
        val am = getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
        runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0) }
            .onFailure { DiagLog.w("Could not set call volume: ${it.message}") }
    }

    private var encryptionProblem = false

    /** null: on, not yet confirmed; true: remote audio decrypted; false: off. */
    private fun showEncryption(ok: Boolean?) {
        if (encryptionProblem) return
        binding.encryption.text = when (ok) {
            true -> "🔒 Ende-zu-Ende-verschlüsselt"
            null -> "🔒 Verschlüsselung an"
            false -> "Nicht Ende-zu-Ende-verschlüsselt"
        }
    }

    /** Who is in the call, live: „Im Gespräch: ich, Oma, Paul“. */
    private fun showParticipants(r: Room) {
        val others = r.remoteParticipants.values.map { p ->
            p.name?.takeIf { it.isNotBlank() } ?: p.identity?.value ?: "?"
        }.sorted()
        binding.participants.text = if (others.isEmpty()) "Noch niemand sonst im Gespräch"
            else "Im Gespräch: ich, " + others.joinToString(", ")
    }

    private fun startTimer() {
        timerJob = lifecycleScope.launch {
            while (true) {
                val s = (SystemClock.elapsedRealtime() - (if (connectedAt != 0L) connectedAt else startedAt)) / 1000
                binding.timer.text = "%d:%02d".format(s / 60, s % 60)
                delay(1000)
            }
        }
    }

    private fun status(text: String) {
        binding.status.text = micProblem?.let { "$text\n$it" } ?: text
    }

    private fun endCall(why: String) {
        if (finished) return
        finished = true
        DiagLog.i("Call ended: $why")
        timerJob?.cancel()
        announcer?.release()
        room?.let {
            runCatching { it.disconnect() }
            runCatching { it.release() }
        }
        room = null
        finish()
    }

    override fun onDestroy() {
        if (!finished) endCall("screen closed")
        Updater.busy.decrementAndGet()
        super.onDestroy()
    }
}
