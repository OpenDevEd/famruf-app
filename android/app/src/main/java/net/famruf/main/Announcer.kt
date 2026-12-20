package net.famruf.main

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * The announcement before a call connects without a touch: the ringtone
 * with vibration for a few seconds, then a spoken sentence — never silent. Played on the
 * alarm stream, which sounds in silent and vibrate mode; the alarm volume is
 * raised to maximum for the announcement and restored afterwards.
 */
class Announcer(private val ctx: Context) {

    companion object {
        const val RING_MS = 4000L
    }

    private val ttsReady = CompletableDeferred<Boolean>()
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { status ->
        ttsReady.complete(status == TextToSpeech.SUCCESS)
    }

    private val alarmAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** [sound]: a raw resource to ring with instead of the phone's ringtone (e.g. R.raw.siren). */
    suspend fun announce(text: String, ringMs: Long = RING_MS, sound: Int? = null) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val ringer = when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }
        val saved = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0) }
            .onFailure { DiagLog.w("Could not raise alarm volume: ${it.message}") }
        DiagLog.i("Announcement: ringer=$ringer alarmVolume=$saved/$max (raised to max)")
        try {
            vibrate()
            ring(ringMs, sound)
            speak(text)
        } finally {
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0) }
            DiagLog.i("Announcement done; alarm volume restored to $saved")
        }
    }

    /** Stop speech and vibration at once (the coroutine running announce() is cancelled separately). */
    fun stop() {
        runCatching { tts.stop() }
        runCatching { vibrator().cancel() }
    }

    fun release() {
        stop()
        runCatching { tts.shutdown() }
    }

    private fun vibrator(): Vibrator = if (Build.VERSION.SDK_INT >= 31)
        ctx.getSystemService(VibratorManager::class.java).defaultVibrator
    else @Suppress("DEPRECATION") ctx.getSystemService(Vibrator::class.java)

    private fun vibrate() {
        val v = vibrator()
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 800, 400, 800, 400, 800, 400), -1)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33)
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            else @Suppress("DEPRECATION") v.vibrate(effect, alarmAttrs)
        }.onFailure { DiagLog.w("Vibration failed: ${it.message}") }
    }

    /** The phone's ringtone on the alarm stream for RING_MS; a beep if there is none. */
    private suspend fun ring(ringMs: Long, sound: Int?) {
        val uri = sound?.let { android.net.Uri.parse("android.resource://${ctx.packageName}/$it") }
            ?: RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val mp = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(ctx, uri)
                isLooping = true
                prepare()
                start()
            }
        }.onFailure { DiagLog.w("Ringtone failed (${it.message}); beeping instead") }.getOrNull()
        if (mp == null) { chime(); return }
        try {
            delay(ringMs)
        } finally {
            runCatching { mp.stop(); mp.release() }
        }
    }

    private suspend fun chime() {
        val tg = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }
            .onFailure { DiagLog.w("Chime failed: ${it.message}") }.getOrNull() ?: return
        try {
            repeat(2) {
                tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
                delay(700)
            }
        } finally {
            tg.release()
        }
    }

    private suspend fun speak(text: String) {
        val ok = withTimeoutOrNull(3000) { ttsReady.await() } ?: false
        if (!ok) {
            DiagLog.w("Text-to-speech not available; chime only")
            delay(1500)
            return
        }
        tts.language = Locale.GERMAN
        tts.setAudioAttributes(alarmAttrs)
        val done = CompletableDeferred<Unit>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { done.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { done.complete(Unit) }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "announce")
        try {
            if (withTimeoutOrNull(8000) { done.await() } == null) DiagLog.w("Speech did not finish in 8 s")
        } finally {
            if (!done.isCompleted) runCatching { tts.stop() }
        }
    }
}
