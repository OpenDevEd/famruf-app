package net.famruf.main

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * „Gruppen-GPS-Spuren aufzeichnen“ (0.0.49): off by default, on the family
 * phone's Familie-Telefone tab. While on, every position this phone sees
 * (its own, the Omatelefon's, the other family phones') is appended to a
 * file on this phone only; „Herunterladen“ saves it as GPX, „Löschen“
 * deletes it. Nothing is sent anywhere.
 */
object Traces {
    private fun file(ctx: Context) = File(ctx.filesDir, "traces.csv")

    fun record(ctx: Context, id: String, name: String, lat: Double, lon: Double, at: Long) {
        if (!Config.recordTraces(ctx)) return
        synchronized(this) {
            val clean = name.replace(Regex("[,\\n\\r]"), " ").trim()
            file(ctx).appendText("$id,$clean,$lat,$lon,$at\n")
        }
    }

    private data class P(val id: String, val name: String, val lat: Double, val lon: Double, val at: Long)

    private fun read(ctx: Context): List<P> = synchronized(this) {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        f.readLines().mapNotNull { line ->
            val c = line.split(',')
            if (c.size < 5) null else runCatching { P(c[0], c[1], c[2].toDouble(), c[3].toDouble(), c[4].toLong()) }.getOrNull()
        }
    }

    /** „123 Punkte, 3 Telefone, 10:05–12:40“, or that nothing is recorded. */
    fun summary(ctx: Context): String {
        val ps = read(ctx)
        if (ps.isEmpty()) return "Noch nichts aufgezeichnet."
        val t = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        return "${ps.size} Punkte von ${ps.map { it.id }.distinct().size} Telefonen, " +
            "${t.format(Date(ps.minOf { it.at }))} bis ${t.format(Date(ps.maxOf { it.at }))}"
    }

    /** All recorded points as GPX 1.1: one track per phone, in time order. */
    fun gpx(ctx: Context): String {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<gpx version=\"1.1\" creator=\"Famruf\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for ((_, pts) in read(ctx).groupBy { it.id }) {
            sb.append("  <trk><name>${esc(pts.last().name.ifBlank { "Telefon" })}</name><trkseg>\n")
            for (p in pts.sortedBy { it.at })
                sb.append("    <trkpt lat=\"${p.lat}\" lon=\"${p.lon}\"><time>${iso.format(Date(p.at))}</time></trkpt>\n")
            sb.append("  </trkseg></trk>\n")
        }
        return sb.append("</gpx>\n").toString()
    }

    fun clear(ctx: Context) = synchronized(this) { file(ctx).delete(); Unit }
}
