package net.famruf.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActivityStateTest {
    private val t: (Long) -> String = { "t$it" }

    @Test fun keepsCurrentAndPrevious() {
        val s = ActivityState().entered("still", 10).entered("walking", 20).entered("vehicle", 30)
        assertEquals(ActivityState("vehicle", 30, "walking", 20), s)
    }

    @Test fun ignoresRepeatsUnknownAndOldEvents() {
        val s = ActivityState().entered("walking", 20)
        assertEquals(s, s.entered("walking", 25))
        assertEquals(s, s.entered("tilting", 25))
        assertEquals(s, s.entered("still", 5))
    }

    @Test fun lineForFamily() {
        val f = ActivityState().entered("still", 1).entered("walking", 2).fields()
        assertEquals("Aktivität: zu Fuß seit t2 · davor still seit t1", ActivityState.line(f, t))
        assertEquals("Aktivität: im Fahrzeug seit t5",
            ActivityState.line(ActivityState().entered("vehicle", 5).fields(), t))
    }

    @Test fun lineWhenNothingToReport() {
        assertNull(ActivityState.line(emptyMap(), t))
        assertEquals("Aktivität: auf dem Omatelefon nicht freigegeben", ActivityState.line(mapOf("act" to "off"), t))
        assertEquals("Aktivität: noch keine erkannt", ActivityState.line(ActivityState().fields(), t))
    }
}
