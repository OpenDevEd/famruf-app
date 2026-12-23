package net.famruf.main

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Fall detection on A's phone: a foreground service (type "health") that
 * reads the accelerometer at 50 Hz and feeds [FallDetector].
 *
 * Battery: the wake-up variant of the accelerometer is used where the phone
 * has one, with batching (the sensor hub collects samples and wakes the
 * processor every few seconds). Without it, a partial wake lock keeps the
 * processor running so no fall is missed; that costs more battery and is
 * logged. Every 30 minutes the log gets a line with battery level, samples
 * received and the longest gap between samples (a gap over a second means
 * data was lost while the phone slept).
 *
 * Nothing leaves the phone except, after a fall that nobody cancels, the
 * alarm itself (FallCheckActivity).
 */
class FallService : Service(), SensorEventListener {

    companion object {
        private const val NOTIFICATION_ID = 2001
        private const val SAMPLE_US = 20_000          // 50 Hz
        private const val BATCH_US = 4_000_000        // wake up every ~4 s
        private const val REPORT_MS = 30 * 60 * 1000L
        private const val CHECKIN_MS = CheckIn.PERIOD_MIN * 60 * 1000L

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, FallService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, FallService::class.java))
        }

        @Volatile var running = false
            private set
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var sensorManager: SensorManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val detector = FallDetector()

    private var samples = 0L
    private var lastTs = 0L
    private var maxGapMs = 0L
    private var sensorMode = "?"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("fall-detector").also { it.start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        if (!running) startSensing()
        return START_STICKY
    }

    private fun notification(text: String = getString(R.string.fall_active_text)): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, SetupActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, FallAlarm.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(getString(R.string.fall_active))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun status(text: String) {
        runCatching {
            getSystemService(android.app.NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
        }
    }

    /**
     * Immediate feedback for each stage (testing, step 0b): tones on the alarm
     * stream (heard in silent mode) and a short vibration.
     */
    private fun feedback(tone: Int, ms: Int, repeat: Int, vibrateMs: Long) {
        handler.post {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_ALARM, 80)
                repeat(repeat) { i ->
                    handler.postDelayed({ tg.startTone(tone, ms) }, i * (ms + 120L))
                }
                handler.postDelayed({ tg.release() }, repeat * (ms + 120L) + 200)
            }
            if (vibrateMs > 0) runCatching {
                val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
                    getSystemService(VibratorManager::class.java).defaultVibrator
                else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
                v.vibrate(VibrationEffect.createOneShot(vibrateMs, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun startInForeground() {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun startSensing() {
        val sm = getSystemService(SensorManager::class.java)
        sensorManager = sm
        val wakeUp = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
        val sensor = wakeUp ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) {
            DiagLog.e("Fall detection: this phone has no accelerometer")
            stopSelf()
            return
        }
        if (wakeUp == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "famruf:fall").also { it.acquire() }
            sensorMode = "non-wake-up sensor + wake lock (more battery)"
        } else {
            sensorMode = "wake-up sensor, batched (fifo ${sensor.fifoMaxEventCount})"
        }
        sm.registerListener(this, sensor, SAMPLE_US, BATCH_US, handler)
        running = true
        DiagLog.i("Fall detection on: ${sensor.name}; $sensorMode; battery ${battery()} %")
        handler.postDelayed(::report, REPORT_MS)
        handler.postDelayed(::checkIn, CHECKIN_MS)
    }

    /** The service is awake anyway (wake lock): a reliable trigger for check-ins in Doze. */
    private fun checkIn() {
        Thread { runCatching { CheckIn.sendIfDue(applicationContext) }.onFailure { DiagLog.e("Check-in failed", it) } }.start()
        handler.postDelayed(::checkIn, CHECKIN_MS)
    }

    private fun report() {
        DiagLog.i("Fall detection running: battery ${battery()} %, $samples samples, " +
            "longest gap $maxGapMs ms")
        samples = 0
        maxGapMs = 0
        handler.postDelayed(::report, REPORT_MS)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val tMs = event.timestamp / 1_000_000
        if (lastTs != 0L) {
            val gap = tMs - lastTs
            if (gap > maxGapMs) maxGapMs = gap
        }
        lastTs = tMs
        samples++
        Movement.sample(applicationContext, event.values[0], event.values[1], event.values[2])
        val e = detector.addMs2(tMs, event.values[0], event.values[1], event.values[2]) ?: return
        when (e) {
            is FallDetector.Event.FreeFall ->
                DiagLog.i("Fall stage 1: free fall ${e.durationMs} ms (min %.2f g)".format(e.minG))
            is FallDetector.Event.Impact -> {
                DiagLog.i("Fall stage 2: impact %.1f g".format(e.peakG))
                feedback(ToneGenerator.TONE_PROP_BEEP2, 150, 2, 300)
                status("Aufprall erkannt (%.1f g) – liegt das Telefon still?".format(e.peakG))
            }
            is FallDetector.Event.NoImpact -> {
                DiagLog.i("Fall check: free fall without impact")
                feedback(ToneGenerator.TONE_PROP_BEEP, 80, 1, 0)
            }
            is FallDetector.Event.Moved -> {
                DiagLog.i("Fall check: movement after impact (sd %.2f g, max %.2f g): not a fall".format(e.sdG, e.maxDevG))
                feedback(ToneGenerator.TONE_PROP_NACK, 300, 1, 0)
                status("Bewegung nach dem Aufprall: kein Sturz")
            }
            is FallDetector.Event.Fall -> {
                status(getString(R.string.fall_active_text))
                DiagLog.w("FALL DETECTED: free fall ${e.freeFallMs} ms, min %.2f g, impact %.1f g, still sd %.3f g"
                    .format(e.minG, e.peakG, e.sdG))
                FallAlarm.askPerson(this, "fall")
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun battery(): Int =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    override fun onDestroy() {
        sensorManager?.unregisterListener(this)
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        wakeLock?.let { if (it.isHeld) it.release() }
        if (running) DiagLog.i("Fall detection off")
        running = false
        super.onDestroy()
    }
}
