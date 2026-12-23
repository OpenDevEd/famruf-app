package net.famruf.main

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Callee side: receives the wake-up message. Data messages sent with HIGH
 * priority are delivered even in Doze; the app then has a short window in
 * which it may show a full-screen notification.
 */
class CallMessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        val sentAt = data["sent"]?.toLongOrNull()
        val delay = if (sentAt != null) "${System.currentTimeMillis() - sentAt} ms after sending" else "?"
        DiagLog.i("FCM received: type=${data["type"]} room=${data["room"]} " +
            "priority=${message.priority}/${message.originalPriority} ($delay)")

        if (data["type"] == "status") {
            if (Config.role(this) == Config.Role.CALLER) CheckIn.received(this, data)
            return
        }
        if (data["type"] == "location") {
            if (Config.role(this) == Config.Role.CALLER) Locator.received(this, data)
            return
        }
        if (data["type"] == "locate-request") {
            if (Config.role(this) != Config.Role.CALLEE) return
            val by = Locator.requester(data)
            // The fall-detection service keeps the process alive while the location is found.
            val outing = Locator.isOuting(data)
            // An automatic outing request after the outing was ended here: do not start a new one.
            if (outing && Locator.isAuto(data) && !Locator.outingActive(this)) {
                DiagLog.i("Automatic outing request ignored: no outing running")
                Thread { runCatching { FcmSender.send(Config.alarmTopic(this), mapOf("type" to "outing-end")) } }.start()
                return
            }
            Thread { runCatching { Locator.answer(applicationContext, by, outing) }
                .onFailure { DiagLog.e("Location answer failed", it) } }.start()
            return
        }
        if (data["type"] == "event") {
            if (Config.role(this) == Config.Role.CALLER) Events.received(this, data)
            return
        }
        if (data["type"] == "outing-end") {
            when (Config.role(this)) {
                Config.Role.CALLEE -> Locator.endOuting(this, here = false)
                Config.Role.CALLER -> { DiagLog.i("The Omatelefon ended the outing"); OutingService.stop(this, tellOma = false) }
                Config.Role.NONE -> Unit
            }
            return
        }
        if (data["type"] == "position") {
            if (Config.role(this) == Config.Role.CALLER) Positions.received(this, data)
            return
        }
        if (data["type"] == "member") {
            if (Config.role(this) == Config.Role.CALLER) Members.received(this, data)
            return
        }
        if (data["type"] == "crash") {
            if (Config.role(this) == Config.Role.CALLER) CrashReporter.received(this, data)
            return
        }
        if (data["type"] == "status-request") {
            if (Config.role(this) == Config.Role.CALLER) {
                // Another family phone asks: report this one (not our own request coming back).
                if (data["asker"] != Config.deviceId(this)) runCatching { Members.send(this, "request") }
                    .onFailure { DiagLog.e("Family report failed", it) }
                return
            }
            if (Config.role(this) != Config.Role.CALLEE) return
            DiagLog.i("Status requested by a family phone")
            runCatching { CheckIn.send(this, "request") }
                .onFailure { DiagLog.e("Status reply failed", it) }
            runCatching { Updater.checkNow(this) }.onFailure { DiagLog.e("Update check failed", it) }
            return
        }
        if (data["type"] == "update") {
            Updater.onMessage(this, data)
            return
        }
        if (data["type"] == "alarm") {
            if (Config.role(this) != Config.Role.CALLER) {
                DiagLog.w("Alarm ignored: this phone is not set up as a family phone (Familie)")
                return
            }
            val room = data["room"] ?: return
            FallAlarm.showAlarm(this, room, data["reason"] ?: "?", data["caller"] ?: "?", data["name"] ?: "")
            return
        }
        if (Config.role(this) != Config.Role.CALLEE) {
            DiagLog.w("Ignored: this phone is not set up as the callee")
            return
        }
        when (data["type"]) {
            "call" -> {
                val room = data["room"] ?: return
                CallNotifier.showIncoming(this, room, data["caller"] ?: "?")
            }
            "ping" -> DiagLog.i("Self-test ping received")
            else -> DiagLog.w("Unknown message type")
        }
    }

    override fun onNewToken(token: String) {
        DiagLog.i("FCM token refreshed")
    }
}
