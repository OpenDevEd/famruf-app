package net.famruf.main

import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficTest {
    private val ok = mapOf("battery" to "64", "charging" to "0", "fall" to "an", "versionCode" to "30", "update" to "")

    @Test fun noReportYet() = assertEquals(Traffic.Level.GREY, Traffic.of(null, 0, 30).level)

    @Test fun allFine() = assertEquals(Traffic.Light(Traffic.Level.GREEN, "Alles in Ordnung"), Traffic.of(ok, 3, 30))

    @Test fun silentIsRed() {
        val l = Traffic.of(ok, 70, 30)
        assertEquals(Traffic.Level.RED, l.level)
        assertEquals("Meldet sich seit 70 min nicht – Akku leer, aus oder kein Netz?", l.text)
        assertEquals("Meldet sich seit 3 Std. nicht – Akku leer, aus oder kein Netz?", Traffic.of(ok, 190, 30).text)
    }

    @Test fun lowBatteryUnlessCharging() {
        assertEquals(Traffic.Light(Traffic.Level.AMBER, "Akku 12 % – bitte laden"), Traffic.of(ok + ("battery" to "12"), 3, 30))
        assertEquals(Traffic.Level.GREEN, Traffic.of(ok + mapOf("battery" to "12", "charging" to "1"), 3, 30).level)
    }

    @Test fun severalProblemsAllListed() {
        val l = Traffic.of(ok + mapOf("battery" to "10", "fall" to "an (läuft nicht!)"), 3, 30)
        assertEquals(Traffic.Level.AMBER, l.level)
        assertEquals("Akku 10 % – bitte laden\nSturzerkennung läuft nicht – App auf dem Omatelefon öffnen", l.text)
    }

    @Test fun olderVersionOnlyWhenNoUpdateUnderway() {
        assertEquals("Ältere Version 0.0.28", Traffic.of(ok + mapOf("versionCode" to "28", "versionName" to "0.0.28"), 3, 30).text)
        assertEquals("Update wartet – am Omatelefon „Neue Version“ tippen",
            Traffic.of(ok + mapOf("versionCode" to "28", "update" to "Automatische Installation nicht möglich."), 3, 30).text)
    }
}
