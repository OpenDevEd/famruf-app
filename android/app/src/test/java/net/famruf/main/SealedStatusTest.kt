package net.famruf.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class SealedStatusTest {
    private val key = SealedStatus.key("test-secret")
    private val fields = mapOf(
        "versionName" to "0.0.19-step0b", "battery" to "43",
        "fall" to "an (läuft nicht!)", "name" to "Oma & Opa = 2",
    )

    @Test fun roundTrip() = assertEquals(fields, SealedStatus.open(SealedStatus.seal(fields, key), key))

    @Test fun contentIsNotVisible() {
        val raw = String(Base64.getDecoder().decode(SealedStatus.seal(fields, key)), Charsets.ISO_8859_1)
        listOf("0.0.19", "battery", "Oma").forEach { assert(!raw.contains(it)) { it } }
    }

    @Test fun wrongKeyGivesNull() =
        assertNull(SealedStatus.open(SealedStatus.seal(fields, key), SealedStatus.key("other")))

    @Test fun changedDataGivesNull() {
        val b = Base64.getDecoder().decode(SealedStatus.seal(fields, key))
        b[20] = (b[20].toInt() xor 1).toByte()
        assertNull(SealedStatus.open(Base64.getEncoder().encodeToString(b), key))
    }

    @Test fun freshIvEachTime() =
        assertNotEquals(SealedStatus.seal(fields, key), SealedStatus.seal(fields, key))

    @Test fun emptyAndSpecialValues() {
        val f = mapOf("a" to "", "b=c" to "d&e", "ü" to "%20")
        assertEquals(f, SealedStatus.decode(SealedStatus.encode(f)))
    }
}
