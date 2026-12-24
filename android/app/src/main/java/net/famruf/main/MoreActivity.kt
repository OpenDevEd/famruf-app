package net.famruf.main

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * „Mehr“ on the family phone (0.0.32), opened by „…“ on the home screen.
 * Across the top: back, Familie-Telefone, Updates, Einrichtung & Tests.
 * It opens on Ereignisse; the icons switch the page (the open page's icon
 * is highlighted); back returns home. „Wo ist …?“ is a pill on the home
 * screen itself.
 */
class MoreActivity : AppCompatActivity() {

    private enum class Page { EVENTS, LOGS, PHONES, UPDATES }

    private var page = Page.PHONES
    private lateinit var bar: android.widget.FrameLayout
    private lateinit var title: TextView
    private lateinit var body: LinearLayout
    private var ticker: Job? = null
    private var refresher: (() -> Unit)? = null
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        bar = android.widget.FrameLayout(this)
        root.addView(bar)
        title = TextView(this).apply {
            textSize = 26f; typeface = Typeface.DEFAULT_BOLD
            setPadding(px(20), px(4), px(20), px(8))
        }
        root.addView(title)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), 0, px(20), px(24))
        }
        root.addView(ScrollView(this).apply { addView(body) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        show(when (Tabs.from(intent, Tabs.Tab.PHONES)) {
            Tabs.Tab.EVENTS -> Page.EVENTS
            Tabs.Tab.LOGS -> Page.LOGS
            Tabs.Tab.PHONES -> Page.PHONES
            Tabs.Tab.UPDATES -> Page.UPDATES
            else -> Page.PHONES
        })
    }

    override fun onResume() {
        super.onResume()
        Updater.screenOpen = true
        ticker = lifecycleScope.launch { while (true) { refresher?.invoke(); delay(2000) } }
    }

    override fun onPause() {
        Updater.screenOpen = false
        ticker?.cancel()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    private fun back() = finish()

    private fun show(p: Page) {
        page = p
        body.removeAllViews()
        bar.removeAllViews()
        val sel = when (p) { Page.EVENTS -> Tabs.Tab.EVENTS; Page.LOGS -> Tabs.Tab.LOGS; Page.PHONES -> Tabs.Tab.PHONES; Page.UPDATES -> Tabs.Tab.UPDATES }
        bar.addView(Tabs.bar(this, sel, tabs = true) { t ->
            when (t) {
                Tabs.Tab.EVENTS -> { show(Page.EVENTS); true }
                Tabs.Tab.LOGS -> { show(Page.LOGS); true }
                Tabs.Tab.PHONES -> { show(Page.PHONES); true }
                Tabs.Tab.UPDATES -> { show(Page.UPDATES); true }
                Tabs.Tab.SETUP -> false
            }
        })
        when (p) {
            Page.EVENTS -> eventsPage()
            Page.LOGS -> logsPage()
            Page.PHONES -> phonesPage()
            Page.UPDATES -> updatesPage()
        }
        refresher?.invoke()
    }

    private fun eventsPage() {
        title.text = "Ereignisse"
        val t = text("", 17f)
        body.addView(t)
        body.addView(note("Was das Omatelefon gemeldet hat: Updates, Probleme, Abstürze. Nur auf diesem Telefon gespeichert."), lp(top = 16))
        refresher = { t.text = Events.recent(this, 30).removePrefix("Letzte Ereignisse:\n").ifEmpty { "Noch keine." } }
    }

    /** This phone's technical log (moved here from „Einrichtung & Tests“). */
    private fun logsPage() {
        title.text = "Protokoll"
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Kopieren") {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Famruf-Protokoll", DiagLog.tail(400)))
                Actions.toast(this@MoreActivity, "Protokoll kopiert")
            })
            addView(button("Leeren") { DiagLog.clear(); refresher?.invoke() }.apply {
                // Test for the crash recorder: long-press „Leeren“, then confirm.
                setOnLongClickListener {
                    androidx.appcompat.app.AlertDialog.Builder(this@MoreActivity)
                        .setTitle("Absturz testen?")
                        .setMessage("Die App stürzt absichtlich ab. Beim nächsten Öffnen erscheint der Fehlerbericht.")
                        .setPositiveButton("Abstürzen") { _, _ -> throw RuntimeException("Test crash (Famruf crash recorder)") }
                        .setNegativeButton("Abbrechen", null)
                        .show()
                    true
                }
            })
        })
        val t = text("", 11f).apply { typeface = android.graphics.Typeface.MONOSPACE }
        body.addView(t, lp(top = 8))
        refresher = { val s = DiagLog.tail(); if (t.text.toString() != s) t.text = s }
    }

    private fun phonesPage() {
        title.text = "Gruppe"
        val t = text("", 17f)
        body.addView(t)
        body.addView(note("Jedes Familie-Telefon meldet einmal am Tag seine Version. " +
            "Meldet sich eines ${Members.SILENT_H} Stunden nicht, wird es markiert."), lp(top = 16))
        body.addView(heading("GPS-Spuren"), lp(top = 24))
        body.addView(androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "Gruppen-GPS-Spuren aufzeichnen"; textSize = 18f
            isChecked = Config.recordTraces(this@MoreActivity)
            setOnCheckedChangeListener { _, on ->
                Config.setRecordTraces(this@MoreActivity, on)
                DiagLog.i("Recording group GPS traces switched ${if (on) "on" else "off"}")
            }
        })
        val traceInfo = text("", 15f)
        body.addView(traceInfo)
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Herunterladen") {
                saveGpx.launch("famruf-spuren-" + java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.ROOT)
                    .format(java.util.Date()) + ".gpx")
            })
            addView(button("Löschen") {
                androidx.appcompat.app.AlertDialog.Builder(this@MoreActivity)
                    .setTitle("Aufzeichnung löschen?")
                    .setPositiveButton("Löschen") { _, _ -> Traces.clear(this@MoreActivity); refresher?.invoke() }
                    .setNegativeButton("Abbrechen", null).show()
            })
        })
        body.addView(note("Zeichnet jeden Standort auf, den dieses Telefon sieht (eigener, Omatelefon, " +
            "andere Familie-Telefone auf der Karte), nur auf diesem Telefon. „Herunterladen“ speichert eine GPX-Datei."))
        refresher = {
            t.text = "Omatelefon:\n" + PhoneStatus.all(this) + "\n\n" + Members.shown(this)
            traceInfo.text = Traces.summary(this)
        }
    }

    private val saveGpx = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching { contentResolver.openOutputStream(uri)?.use { it.write(Traces.gpx(this).toByteArray()) } }
            .onSuccess { Actions.toast(this, "GPX-Datei gespeichert") }
            .onFailure { DiagLog.e("GPX export failed", it); Actions.toast(this, "Speichern fehlgeschlagen") }
    }

    private fun updatesPage() {
        title.text = "Updates"
        val own = text("", 17f)
        body.addView(heading("Dieses Telefon"))
        body.addView(own)
        val install = button("Jetzt installieren") { Updater.confirmNow(this) }
        body.addView(install)
        body.addView(heading("Omatelefon"), lp(top = 24))
        val oma = text("", 17f)
        body.addView(oma)
        val result = text("", 16f, bold = true)
        body.addView(button("Nach Updates suchen") {
            Actions.checkUpdates(this) { r ->
                val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
                result.text = if (r.endsWith("…") && !r.contains("\n")) r else "Ergebnis ($at):\n$r"
                result.visibility = View.VISIBLE
            }
        }, lp(top = 16))
        result.visibility = View.GONE
        body.addView(result, lp(top = 8))
        body.addView(note("Sucht auf diesem Telefon und fragt das Omatelefon und die anderen Familie-Telefone."))
        refresher = {
            own.text = "Version ${BuildConfig.VERSION_NAME}" + (Updater.state(this)?.let { "\n$it" } ?: "")
            install.visibility = if (Updater.needsConfirm(this)) View.VISIBLE else View.GONE
            oma.text = PhoneStatus.shown(this)
        }
    }

    private fun heading(t: String) = text(t, 20f, bold = true).apply { setPadding(0, px(8), 0, px(4)) }

    private fun note(t: String) = text(t, 14f).apply { setTextColor(androidx.core.content.ContextCompat.getColor(this@MoreActivity, R.color.muted)) }

    private fun text(t: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; if (bold) typeface = Typeface.DEFAULT_BOLD
        setTextIsSelectable(true)
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 16f
        setOnClickListener { onClick() }
    }

    private fun lp(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(top) }

    private fun px(v: Int) = (v * dp).toInt()
}
