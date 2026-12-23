package net.famruf.main

/**
 * What the Omatelefon is doing (still, on foot, in a vehicle …): the current
 * activity and the one before, each with the time it started. A state, not
 * a trace: older entries are dropped. Plain Kotlin, so it can be tested
 * without Android; [Activities] feeds it from Google's activity recognition.
 */
data class ActivityState(
    val act: String = "",
    val since: Long = 0,
    val prev: String = "",
    val prevSince: Long = 0,
) {
    /** An activity started at [at]. Repeats and out-of-order events change nothing. */
    fun entered(newAct: String, at: Long): ActivityState = when {
        newAct !in LABELS -> this
        newAct == act -> this
        at < since -> this
        else -> ActivityState(newAct, at, act, since)
    }

    fun fields(): Map<String, String> = mapOf(
        "act" to act, "actSince" to since.toString(), "actPrev" to prev, "actPrevSince" to prevSince.toString())

    companion object {
        const val STILL = "still"
        const val WALKING = "walking"
        const val RUNNING = "running"
        const val BICYCLE = "bicycle"
        const val VEHICLE = "vehicle"
        /** Not activities: why there is none to report. */
        const val OFF = "off"
        const val NO_PERMISSION = "permission"

        val LABELS = mapOf(
            STILL to "still",
            WALKING to "zu Fuß",
            RUNNING to "laufend",
            BICYCLE to "auf dem Fahrrad",
            VEHICLE to "im Fahrzeug",
        )

        fun from(f: Map<String, String>): ActivityState = ActivityState(
            f["act"] ?: "", f["actSince"]?.toLongOrNull() ?: 0,
            f["actPrev"] ?: "", f["actPrevSince"]?.toLongOrNull() ?: 0)

        /**
         * The line for the family phone, or null if the Omatelefon sent no
         * activity at all (an older version). [time] formats a moment.
         */
        fun line(f: Map<String, String>, time: (Long) -> String): String? {
            val a = f["act"] ?: return null
            return when (a) {
                OFF -> "Aktivität: auf dem Omatelefon nicht freigegeben"
                NO_PERMISSION -> "Aktivität: auf dem Omatelefon nicht erlaubt (Prüfliste dort)"
                "" -> "Aktivität: noch keine erkannt"
                else -> {
                    val s = from(f)
                    buildString {
                        append("Aktivität: ${LABELS[a] ?: a} seit ${time(s.since)}")
                        LABELS[s.prev]?.let { append(" · davor $it seit ${time(s.prevSince)}") }
                    }
                }
            }
        }
    }
}
