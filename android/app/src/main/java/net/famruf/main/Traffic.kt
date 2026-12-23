package net.famruf.main

/**
 * The Familie home screen's traffic light (ui.md, update b): the
 * Omatelefon's last report turned into one sentence that says what to do.
 * Plain Kotlin, tested without Android.
 */
object Traffic {
    enum class Level { GREY, GREEN, AMBER, RED }

    /** [text]: every problem, one per line (0.0.36: no „und 1 weiteres“). */
    data class Light(val level: Level, val text: String)

    /**
     * [f]: the Omatelefon's last report (null: none yet); [ageMin]: minutes
     * since it was sent; [ownVersionCode]: this phone's version.
     */
    fun of(f: Map<String, String>?, ageMin: Long, ownVersionCode: Int, staleMin: Long = 60): Light {
        if (f == null) return Light(Level.GREY, "Noch keine Meldung vom Omatelefon")
        if (ageMin >= staleMin) {
            val since = if (ageMin < 120) "$ageMin min" else "${ageMin / 60} Std."
            return Light(Level.RED, "Meldet sich seit $since nicht – Akku leer, aus oder kein Netz?")
        }
        val problems = mutableListOf<String>()
        val battery = f["battery"]?.toIntOrNull()
        if (battery != null && battery <= 15 && f["charging"] != "1") problems += "Akku $battery % – bitte laden"
        val fall = f["fall"] ?: ""
        if (fall.contains("läuft nicht")) problems += "Sturzerkennung läuft nicht – App auf dem Omatelefon öffnen"
        else if (fall == "aus") problems += "Sturzerkennung ist aus"
        val update = f["update"] ?: ""
        if (update.contains("Jetzt installieren") || update.contains("nicht möglich"))
            problems += "Update wartet – am Omatelefon „Neue Version“ tippen"
        val vc = f["versionCode"]?.toIntOrNull()
        if (vc != null && vc < ownVersionCode && update.isBlank()) problems += "Ältere Version ${f["versionName"]}"
        return if (problems.isEmpty()) Light(Level.GREEN, "Alles in Ordnung")
            else Light(Level.AMBER, problems.joinToString("\n"))
    }
}
