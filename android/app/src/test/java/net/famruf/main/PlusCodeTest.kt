package net.famruf.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlusCodeTest {
    // Vectors from the reference implementation's test data (encoding.csv).
    @Test fun referenceTenDigits() {
        assertEquals("7FG49QCJ+2V", PlusCode.encode(20.3700625, 2.7821875, 10))
        assertEquals("7FG49QCJ+2VX", PlusCode.encode(20.3701135, 2.78223535, 11))
    }

    @Test fun negativeAndWrapped() {
        // Same point given as -180 and +180 longitude.
        assertEquals(PlusCode.encode(10.0, -180.0), PlusCode.encode(10.0, 180.0))
        assertTrue(PlusCode.encode(-41.2730625, 174.7859375, 10).startsWith("4VCPPQGP+"))
    }

    @Test fun elevenExtendsTen() {
        val ten = PlusCode.encode(52.520008, 13.404954, 10)
        val eleven = PlusCode.encode(52.520008, 13.404954, 11)
        assertEquals(ten, eleven.dropLast(1))
        assertEquals(12, eleven.length)
        assertEquals('+', eleven[8])
    }
}
