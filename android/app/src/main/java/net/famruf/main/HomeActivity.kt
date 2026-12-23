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

    private fun familyHome(): View {
        val root = column()
        val banner = updateBanner(large = false)
        root.addView(banner)
        val name = text("", 30f, bold = true)
        root.addView(header(name) { familyMenu(it) })

        val dot = text("●", 30f)
        val sentence = text("", 22f)
        val age = text("", 16f).apply { setTextColor(Color.DKGRAY) }
        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(14), px(16), px(14))
            background = rounded(Color.rgb(245, 245, 245))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(dot)
                addView(sentence.apply { setPadding(px(10), 0, 0, 0) })
            })
            addView(age)
            setOnClickListener { details() }
        }
        root.addView(statusBox, lp(top = 24))
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val call = bigButton("", Color.rgb(27, 94, 32), 150) { Actions.call(this) }
        root.addView(call, lp(bottom = 24))

        refresher = {
            showBanner(banner)
            val f = PhoneStatus.fields(this)
            val oma = f?.get("name")?.takeIf { it.isNotBlank() } ?: "Omatelefon"
            name.text = oma
            call.text = "$oma anrufen"
            val at = PhoneStatus.lastAt(this)
            val ageMin = if (at > 0) (System.currentTimeMillis() - at) / 60_000 else 0
            val light = Traffic.of(f, ageMin, BuildConfig.VERSION_CODE, CheckIn.STALE_MIN)
            dot.setTextColor(when (light.level) {
                Traffic.Level.GREY -> Color.GRAY
                Traffic.Level.GREEN -> Color.rgb(46, 125, 50)
                Traffic.Level.AMBER -> Color.rgb(239, 160, 0)
                Traffic.Level.RED -> Color.rgb(198, 40, 40)
            })
            sentence.text = light.text + if (light.more > 0) " (und ${light.more} weiteres)" else ""
            age.text = if (at > 0) "gemeldet " + ago(at) + " · antippen für mehr" else "„…“ → „Nach Updates suchen“ fragt es an"
        }
        refresher?.invoke()
        return root
    }

    private fun familyMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Wo ist ${omaName()}?")
        m.menu.add(0, 2, 1, "Letzte Ereignisse")
        m.menu.add(0, 3, 2, "Familie-Telefone")
        m.menu.add(0, 4, 3, "Nach Updates suchen")
        m.menu.add(0, 5, 4, "Einrichtung & Tests")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> whereIs()
                2 -> info("Letzte Ereignisse", Events.recent(this, 20).ifEmpty { "Noch keine." })
                3 -> info("Familie-Telefone", Members.shown(this))
                4 -> Actions.checkUpdates(this)
                5 -> startActivity(Intent(this, SetupActivity::class.java))
            }
            true
        }
        m.show()
    }

    private fun omaName() = PhoneStatus.fields(this)?.get("name")?.takeIf { it.isNotBlank() } ?: "das Omatelefon"

    private fun details() {
        val ev = Events.recent(this, 5)
        info(omaName().replaceFirstChar { it.uppercase() }, PhoneStatus.shown(this) + if (ev.isEmpty()) "" else "\n\n$ev")
    }

    /** „Wo ist Oma?“: asks (the Omatelefon shows a notice), then shows the answer as it arrives. */
    private fun whereIs() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Locator.request(this@HomeActivity) }.onFailure { DiagLog.e("Location request failed", it) }.isSuccess
            }
            if (!ok) { Actions.toast(this@HomeActivity, "Omatelefon nicht erreichbar"); return@launch }
            val d = AlertDialog.Builder(this@HomeActivity)
                .setTitle("Wo ist ${omaName()}?")
                .setMessage(Locator.shown(this@HomeActivity))
                .setPositiveButton("Karte") { _, _ ->
                    val i = Locator.mapIntent(this@HomeActivity)
                    if (i == null) Actions.toast(this@HomeActivity, "Noch kein Standort")
                    else runCatching { startActivity(i) }.onFailure { Actions.toast(this@HomeActivity, "Keine Karten-App gefunden") }
                }
                .setNeutralButton("Kopieren") { _, _ ->
                    val t = Locator.copyText(this@HomeActivity)
                    if (t == null) Actions.toast(this@HomeActivity, "Noch kein Standort") else {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Omatelefon", t))
                        Actions.toast(this@HomeActivity, "Kopiert: $t")
                    }
                }
                .setNegativeButton("Schließen", null)
                .show()
            while (d.isShowing) {
                delay(2000)
                d.setMessage(Locator.shown(this@HomeActivity))
            }
        }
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
            background = rounded(Color.rgb(232, 240, 254))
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
        m.menu.add(0, 3, 2, "Einstellungen")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> info("Was sieht die Familie?", shared())
                2 -> Updater.confirmNow(this)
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
        background = rounded(Color.rgb(255, 224, 178))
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

    private fun header(left: View, menu: (View) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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

    private fun rounded(color: Int, radiusDp: Int = 14) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * dp
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(top); bottomMargin = px(bottom) }

    private fun px(v: Int) = (v * dp).toInt()

    private fun ago(at: Long) = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS).toString() + " (" +
        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at)) + ")"
}
