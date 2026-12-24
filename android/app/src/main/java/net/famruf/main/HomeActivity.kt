package net.famruf.main

import android.Manifest
import android.animation.ObjectAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextClock
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The everyday screen (0.0.30, ui.md update b): one main action and one
 * status line; everything else behind „…“.
 *
 * Familie: the Omatelefon's status as one sentence (tap: details) and
 * „<Name> anrufen“. Omatelefon: date and time, „Familie anrufen“, „HILFE“;
 * „…“ opens with a tap, „Einstellungen“ in it needs a long drag.
 * „Einrichtung & Tests“ ([SetupActivity]) is the former single screen.
 */
class HomeActivity : AppCompatActivity() {

    private var shownRole: Config.Role? = null
    private var ticker: Job? = null
    private var refresher: (() -> Unit)? = null
    private val dp get() = resources.displayMetrics.density

    override fun onResume() {
        super.onResume()
        val role = Config.role(this)
        if (role != shownRole) {
            shownRole = role
            setContentView(when (role) {
                Config.Role.CALLER -> familyHome()
                Config.Role.CALLEE -> omaHome()
                Config.Role.NONE -> notSetUp()
            })
            if (role != Config.Role.NONE) Actions.startup(this)
        }
        Updater.screenOpen = true
        if (role == Config.Role.CALLER) Actions.showCrash(this)
        ticker = lifecycleScope.launch { while (true) { refresher?.invoke(); delay(2000) } }
    }

    override fun onPause() {
        Updater.screenOpen = false
        ticker?.cancel()
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Actions.REQ_CALL_MIC) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) Actions.call(this)
            else Actions.toast(this, "Ohne Mikrofon kein Anruf")
        }
    }

    // --- Familie ---

    private enum class Pill { DETAILS, WHERE }
    private var openPill: Pill? = null

    private fun familyHome(): View {
        val root = column()
        val banner = updateBanner(large = false)
        root.addView(banner)
        val name = text("", 30f, bold = true)
        var onMap: () -> Unit = {}
        val mapIcon = android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_map)
            contentDescription = "Wo ist …?"
            tooltipText = "Wo ist …?"
            background = null
            setPadding(px(12), px(12), px(12), px(12))
            layoutParams = LinearLayout.LayoutParams(px(60), px(60))
            setOnClickListener { onMap() }
        }
        root.addView(header(name, mapIcon) { startActivity(Intent(this, MoreActivity::class.java)) })

        val dot = text("●", 30f)
        val sentence = text("", 22f)
        val age = text("", 16f).apply { setTextColor(c(R.color.muted)) }
        val pills = mutableMapOf<Pill, TextView>()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(12))
            background = box()
        }
        val panelText = text("", 17f).apply { setTextIsSelectable(true) }
        val whereButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(smallButton("Jetzt fragen") { askWhere() })
            addView(smallButton("Kopieren") { copyPlace() })
            addView(smallButton("Karte") { openMap() })
        }
        panel.addView(panelText)
        panel.addView(whereButtons)

        fun toggle(p: Pill) {
            openPill = if (openPill == p) null else p
            refresher?.invoke()
        }
        onMap = { startActivity(Intent(this, MapActivity::class.java)) }

        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(14), px(16), px(14))
            background = box()
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(dot)
                addView(sentence.apply { setPadding(px(10), 0, 0, 0) })
            })
            addView(age)
            setOnClickListener { toggle(Pill.DETAILS) }
        }
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((p, label) in listOf(Pill.DETAILS to "Details", Pill.WHERE to "Wo ist …?")) {
                val v = pill(label) { toggle(p) }
                pills[p] = v
                addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { rightMargin = px(8) })
            }
        }
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(statusBox, lp(top = 20))
            addView(android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(pillRow)
            }, lp(top = 12))
            addView(panel, lp(top = 8))
        }
        root.addView(android.widget.ScrollView(this).apply { addView(middle) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val call = bigButton("", Color.rgb(27, 94, 32), 150) { Actions.call(this) }
        root.addView(call, lp(top = 12, bottom = 24))

        refresher = {
            showBanner(banner)
            val f = PhoneStatus.fields(this)
            val oma = f?.get("name")?.takeIf { it.isNotBlank() } ?: "Omatelefon"
            name.text = oma
            call.text = "$oma anrufen"
            pills[Pill.WHERE]?.text = "Wo ist $oma?"
            val at = PhoneStatus.lastAt(this)
            val ageMin = if (at > 0) (System.currentTimeMillis() - at) / 60_000 else 0
            val light = Traffic.of(f, ageMin, BuildConfig.VERSION_CODE, CheckIn.STALE_MIN)
            dot.setTextColor(when (light.level) {
                Traffic.Level.GREY -> c(R.color.muted)
                Traffic.Level.GREEN -> Color.rgb(46, 125, 50)
                Traffic.Level.AMBER -> Color.rgb(239, 160, 0)
                Traffic.Level.RED -> Color.rgb(198, 40, 40)
            })
            sentence.text = light.text
            age.text = if (at > 0) "gemeldet " + ago(at) else "„…“ → Updates fragt es an"
            pills.forEach { (p, v) -> stylePill(v, p == openPill) }
            panel.visibility = if (openPill == null) View.GONE else View.VISIBLE
            whereButtons.visibility = if (openPill == Pill.WHERE) View.VISIBLE else View.GONE
            val t = when (openPill) {
                Pill.DETAILS -> PhoneStatus.shown(this)
                Pill.WHERE -> Locator.shown(this) + "\n\nBeim Fragen erscheint auf dem Omatelefon ein Hinweis."
                null -> ""
            }
            if (panelText.text.toString() != t) panelText.text = t
        }
        refresher?.invoke()
        return root
    }

    private fun askWhere() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Locator.request(this@HomeActivity) }.onFailure { DiagLog.e("Location request failed", it) }.isSuccess
            }
            Actions.toast(this@HomeActivity, if (ok) "Omatelefon wird gefragt …" else "Omatelefon nicht erreichbar")
            refresher?.invoke()
        }
    }

    private fun copyPlace() {
        val t = Locator.copyText(this) ?: return Actions.toast(this, "Noch kein Standort")
        getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("Omatelefon", t))
        Actions.toast(this, "Kopiert: $t")
    }

    private fun openMap() {
        val i = Locator.mapIntent(this) ?: return Actions.toast(this, "Noch kein Standort")
        runCatching { startActivity(i) }.onFailure { Actions.toast(this, "Keine Karten-App gefunden") }
    }

    private fun pill(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 17f
        setPadding(px(18), px(10), px(18), px(10))
        setOnClickListener { onClick() }
    }

    private fun stylePill(v: TextView, open: Boolean) {
        v.background = GradientDrawable().apply {
            cornerRadius = 100 * dp
            if (open) setColor(Color.rgb(27, 94, 32)) else { setColor(c(R.color.pill_fill)); setStroke(px(2), c(R.color.pill_text)) }
        }
        v.setTextColor(if (open) Color.WHITE else c(R.color.pill_text))
    }

    private fun smallButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 15f
        setOnClickListener { onClick() }
    }

    // --- Omatelefon ---

    private fun omaHome(): View {
        val root = column()
        val banner = updateBanner(large = true)
        root.addView(banner)
        val date = TextClock(this).apply {
            format12Hour = "EEEE, d. MMMM"; format24Hour = "EEEE, d. MMMM"; textSize = 22f
        }
        root.addView(header(date) { omaMenu(it) })
        root.addView(TextClock(this).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"; textSize = 64f; typeface = Typeface.DEFAULT_BOLD
        })
        val notice = text("", 17f).apply {
            setPadding(px(12), px(10), px(12), px(10))
            background = rounded(c(R.color.notice_fill))
            visibility = View.GONE
        }
        root.addView(notice, lp(top = 12))
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(bigButton("Familie anrufen", Color.rgb(27, 94, 32), 170) { Actions.call(this) }, lp())
        root.addView(View(this), LinearLayout.LayoutParams(1, px(48)))
        root.addView(bigButton("HILFE", Color.rgb(183, 28, 28), 110) { help() }, lp(bottom = 24))

        refresher = {
            showBanner(banner)
            val asked = Locator.lastAsked(this)
            notice.visibility = if (asked != null) View.VISIBLE else View.GONE
            if (asked != null) notice.text = asked
        }
        refresher?.invoke()
        return root
    }

    /** HILFE: five seconds to cancel (a brush of the hand), then the alarm to everyone. */
    private fun help() {
        var left = 5
        var cancelled = false
        val d = AlertDialog.Builder(this)
            .setTitle("Hilfe wird gerufen")
            .setMessage("in $left Sekunden …")
            .setNegativeButton("Abbrechen") { _, _ -> cancelled = true; DiagLog.i("Help cancelled") }
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            while (left > 0 && !cancelled) {
                delay(1000); left--
                d.setMessage("in $left Sekunden …")
            }
            if (cancelled) return@launch
            d.dismiss()
            Actions.alarm(this@HomeActivity, "help")
        }
    }

    private fun omaMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Was sieht die Familie?")
        if (Updater.needsConfirm(this)) m.menu.add(0, 2, 1, "Neue Version installieren")
        if (Locator.outingActive(this)) m.menu.add(0, 4, 2, "Ausflug verlassen")
        m.menu.add(0, 3, 2, "Einstellungen")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> info("Was sieht die Familie?", shared())
                2 -> Updater.confirmNow(this)
                4 -> { Locator.leaveOuting(this); refresher?.invoke(); Actions.toast(this, "Ausflug verlassen") }
                3 -> dragToOpen()
            }
            true
        }
        m.show()
    }

    private fun shared(): String = buildString {
        append("Alle 15 Minuten, verschlüsselt: Akku, Version, ob die Sturzerkennung läuft, " +
            "wann das Telefon zuletzt bewegt wurde.")
        append("\n\nSturzerkennung: ${if (Config.fallDetection(this@HomeActivity)) "an" else "aus"}.")
        append("\n\nStandort: " + if (Config.locationSharing(this@HomeActivity))
            "nur auf Anfrage. Jede Anfrage wird hier angezeigt." else "nicht freigegeben.")
        append("\n\nAktivität (still, zu Fuß, im Fahrzeug …): ")
        if (Config.activitySharing(this@HomeActivity)) {
            append("freigegeben.")
            Activities.line(Activities.fields(this@HomeActivity))?.let { append(" Jetzt: ${it.removePrefix("Aktivität: ")}.") }
        } else append("nicht freigegeben.")
        Locator.lastAsked(this@HomeActivity)?.let { append("\n\nZuletzt: $it") }
        append("\n\nÄndern: „…“ → „Einstellungen“.")
    }

    /**
     * „Einstellungen“ opens only with a long drag (ui.md): the knob must be
     * dragged to the end; let go early and it snaps back. A tap on the
     * track does not jump the knob.
     */
    private fun dragToOpen() {
        val seek = SeekBar(this).apply {
            max = 100
            setPadding(px(24), px(24), px(24), px(24))
            minimumHeight = px(64)
        }
        val d = AlertDialog.Builder(this)
            .setTitle("Einstellungen")
            .setMessage("Zum Öffnen den Knopf ganz nach rechts ziehen.")
            .setView(seek)
            .setNegativeButton("Abbrechen", null)
            .show()
        var last = 0
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) { last = p; return }
                if (p - last > 15) { s.progress = last; return } // a tap, not a drag
                last = p
                if (p >= 97) {
                    d.dismiss()
                    DiagLog.i("Settings opened by the long drag")
                    startActivity(Intent(this@HomeActivity, SetupActivity::class.java))
                }
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {
                if (s.progress < 97) ObjectAnimator.ofInt(s, "progress", 0).setDuration(250).start()
            }
        })
    }

    // --- Not set up ---

    private fun notSetUp(): View {
        refresher = null
        val root = column()
        root.addView(text("Famruf", 30f, bold = true))
        root.addView(text("Dieses Telefon ist noch nicht eingerichtet.", 20f), lp(top = 16))
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(bigButton("Einrichten", Color.rgb(27, 94, 32), 120) {
            startActivity(Intent(this, SetupActivity::class.java))
        }, lp(bottom = 24))
        return root
    }

    // --- Shared pieces ---

    /** Shown only when this phone's update needs a tap (or is under way). */
    private fun updateBanner(large: Boolean): TextView = text("", if (large) 24f else 17f, bold = true).apply {
        setPadding(px(16), px(if (large) 20 else 12), px(16), px(if (large) 20 else 12))
        background = rounded(c(R.color.banner_fill)); setTextColor(c(R.color.banner_text))
        visibility = View.GONE
        setOnClickListener { if (Updater.needsConfirm(this@HomeActivity)) Updater.confirmNow(this@HomeActivity) }
    }

    private fun showBanner(b: TextView) {
        val st = Updater.state(this)
        b.visibility = if (st != null) View.VISIBLE else View.GONE
        if (st == null) return
        val t = if (Updater.needsConfirm(this)) "Neue Version – hier tippen zum Installieren" else st
        if (b.text != t) b.text = t
    }

    private fun header(left: View, extra: View? = null, menu: (View) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (extra != null) addView(extra)
        addView(TextView(context).apply {
            text = "…"; textSize = 32f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = px(64); minHeight = px(56)
            contentDescription = "Mehr"
            setOnClickListener { menu(this) }
        })
    }

    private fun info(title: String, message: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20), px(16), px(20), px(16))
        fitsSystemWindows = true
    }

    private fun text(t: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun bigButton(t: String, color: Int, heightDp: Int, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 28f; isAllCaps = false; setTextColor(Color.WHITE)
        background = rounded(color, 20)
        minimumHeight = px(heightDp)
        setOnClickListener { onClick() }
    }

    private fun rounded(color: Int, radiusDp: Int = 14, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * dp
        if (stroke != null) setStroke(px(2), stroke)
    }

    /** A box on the white page: grey fill and a visible grey border. */
    private fun box() = rounded(c(R.color.box_fill), stroke = c(R.color.box_stroke))

    private fun c(id: Int) = androidx.core.content.ContextCompat.getColor(this, id)

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(top); bottomMargin = px(bottom) }

    private fun px(v: Int) = (v * dp).toInt()

    private fun ago(at: Long) = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS).toString() + " (" +
        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at)) + ")"
}
