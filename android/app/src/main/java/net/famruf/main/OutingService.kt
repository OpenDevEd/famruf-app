package net.famruf.main

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.concurrent.Executors

/**
 * Outing mode on a family phone (0.0.45): keeps going when the app is in
 * the background or the screen is off. While it runs it sends this
 * phone's position every 30 s to the other family phones and asks the
 * Omatelefon every 2 min (silently there, after the one outing notice).
 * Shown as a persistent notification with „Beenden“ (leave); also left by
 * ← on the map screen, and over after the 4 hours. Leaving affects only
 * this phone. If the Omatelefon leaves, it is no longer asked.
 */
class OutingService : Service() {

    companion object {
        @Volatile var running = false
        private const val ACTION_STOP = "net.famruf.main.OUTING_STOP"
        private const val CHANNEL = "outing_v1"
        private const val ID = 0x3600

        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, OutingService::class.java)) }
                .onFailure { DiagLog.e("Outing service could not start", it) }
        }

        /**
         * This phone leaves the outing (0.0.48): its service stops and its pin
         * disappears for the others. Nobody else is affected: the other family
         * phones and the Omatelefon carry on.
         */
        fun leave(ctx: Context) {
            val was = running || Locator.outingActive(ctx)
            Locator.forgetOuting(ctx)
            if (was) Handler(Looper.getMainLooper()).post {
                android.widget.Toast.makeText(ctx.applicationContext, "Du hast den Ausflug verlassen",
                    android.widget.Toast.LENGTH_LONG).show()
            }
            Thread { runCatching { Positions.sendLeave(ctx) }.onFailure { DiagLog.w("Leave not sent: ${it.message}") } }.start()
            if (running) ctx.startService(Intent(ctx, OutingService::class.java).setAction(ACTION_STOP))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var lastSent = 0L
    private val callback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            val loc = r.lastLocation ?: return
            Positions.addOwn(this@OutingService, loc)
            if (System.currentTimeMillis() - lastSent < Positions.PERIOD_S * 1000 - 2000) return
            lastSent = System.currentTimeMillis()
            io.execute { runCatching { Positions.send(this@OutingService, loc) }.onFailure { DiagLog.w("Position not sent: ${it.message}") } }
        }
    }
    private val askOma = object : Runnable {
        override fun run() {
            if (!Locator.outingActive(this@OutingService)) { DiagLog.i("Outing over"); end(); return }
            // The Omatelefon has left the outing: the family phones carry on without asking her.
            if (Locator.omaLeft(this@OutingService)) { handler.postDelayed(this, Locator.OUTING_EVERY_MIN * 60_000); return }
            io.execute { runCatching { Locator.request(this@OutingService, outing = true, auto = true) }
                .onFailure { DiagLog.w("Outing request failed: ${it.message}") } }
            handler.postDelayed(this, Locator.OUTING_EVERY_MIN * 60_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { end(); return START_NOT_STICKY }
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(ID, n)
        if (!running) {
            running = true
            DiagLog.i("Outing started on this phone (until ${Locator.timeOf(Locator.outingUntil(this))})")
            if (Locator.hasForeground(this)) runCatching {
                fused.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 15_000)
                    .setMinUpdateIntervalMillis(10_000).build(), callback, Looper.getMainLooper())
            }.onFailure { DiagLog.w("Own location not available: ${it.message}") }
            handler.postDelayed(askOma, Locator.OUTING_EVERY_MIN * 60_000)
        }
        return START_NOT_STICKY
    }

    private fun end() {
        running = false
        handler.removeCallbacks(askOma)
        runCatching { fused.removeLocationUpdates(callback) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(askOma)
        runCatching { fused.removeLocationUpdates(callback) }
        io.shutdown()
        super.onDestroy()
    }

    private fun notification(): android.app.Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Ausflug", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getBroadcast(this, ID, Intent(this, OutingStopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, ID + 1, Intent(this, MapActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Ausflug läuft bis ${Locator.timeOf(Locator.outingUntil(this))}")
            .setContentText("Dein Standort wird mit der Familie geteilt; das Omatelefon wird alle ${Locator.OUTING_EVERY_MIN} min gefragt.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Dein Standort wird mit der Familie geteilt; das Omatelefon wird alle ${Locator.OUTING_EVERY_MIN} min gefragt."))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Beenden", stop)
            .build()
    }
}

/** „Beenden“ in the outing notification: this phone leaves the outing. */
class OutingStopReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        DiagLog.i("Left the outing from the notification")
        OutingService.leave(ctx)
    }
}
