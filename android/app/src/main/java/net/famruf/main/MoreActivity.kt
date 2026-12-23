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
 * It opens on Familie-Telefone; the update icon switches the page (the
 * open page's icon is highlighted); back returns home. „Wo ist …?“ and
 * the events are pills on the home screen itself.
 */
class MoreActivity : AppCompatActivity() {

    private enum class Page { PHONES, UPDATES }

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
        show(if (Tabs.from(intent, Tabs.Tab.PHONES) == Tabs.Tab.UPDATES) Page.UPDATES else Page.PHONES)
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
        bar.addView(Tabs.bar(this, if (p == Page.PHONES) Tabs.Tab.PHONES else Tabs.Tab.UPDATES, tabs = true) { t ->
            when (t) {
                Tabs.Tab.PHONES -> { show(Page.PHONES); true }
                Tabs.Tab.UPDATES -> { show(Page.UPDATES); true }
                Tabs.Tab.SETUP -> false
            }
        })
        when (p) {
            Page.PHONES -> phonesPage()
            Page.UPDATES -> updatesPage()
        }
        refresher?.invoke()
    }

    private fun phonesPage() {
        title.text = "Familie-Telefone"
        val t = text("", 17f)
        body.addView(t)
        body.addView(note("Jedes Familie-Telefon meldet einmal am Tag seine Version. " +
            "Meldet sich eines ${Members.SILENT_H} Stunden nicht, wird es markiert."), lp(top = 16))
        refresher = { t.text = Members.shown(this).removePrefix("Familie-Telefone:\n") }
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
        body.addView(button("Nach Updates suchen") { Actions.checkUpdates(this) }, lp(top = 16))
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
