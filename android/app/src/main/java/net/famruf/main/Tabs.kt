package net.famruf.main

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout

/**
 * The bar across the top of the family phone's „…“ screens (0.0.32): back,
 * then one icon per screen, used as tabs; the open one is highlighted.
 * Ereignisse, Familie-Telefone and Updates are pages of [MoreActivity], Einrichtung &
 * Tests is [SetupActivity]. Back always returns to the home screen.
 */
object Tabs {
    enum class Tab { EVENTS, LOGS, PHONES, UPDATES, SETUP }

    const val EXTRA_TAB = "tab"

    /** [onTab] handles a tab that this screen can show itself; return false to open the other screen. */
    fun bar(a: Activity, selected: Tab, tabs: Boolean, onTab: (Tab) -> Boolean): View {
        val dp = a.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(4), px(4), px(4))
        }
        fun icon(res: Int, desc: String, on: Boolean, click: () -> Unit) = ImageButton(a).apply {
            setImageResource(res)
            contentDescription = desc
            tooltipText = desc
            setPadding(px(12), px(12), px(12), px(12))
            layoutParams = LinearLayout.LayoutParams(px(60), px(60)).apply { leftMargin = px(4) }
            background = if (on) GradientDrawable().apply { cornerRadius = 100 * dp; setColor(androidx.core.content.ContextCompat.getColor(a, R.color.tab_on)) } else null
            setOnClickListener { click() }
        }
        row.addView(icon(R.drawable.ic_back, "Zurück", false) {
            if (a.isTaskRoot) a.startActivity(Intent(a, HomeActivity::class.java))
            a.finish()
        })
        row.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        if (tabs) {
            for ((t, res, desc) in listOf(
                Triple(Tab.EVENTS, R.drawable.ic_events, "Ereignisse"),
                Triple(Tab.LOGS, R.drawable.ic_logs, "Protokoll"),
                Triple(Tab.PHONES, R.drawable.ic_group, "Familie-Telefone"),
                Triple(Tab.UPDATES, R.drawable.ic_update, "Updates"),
                Triple(Tab.SETUP, R.drawable.ic_settings, "Einrichtung & Tests"),
            )) row.addView(icon(res, desc, t == selected) {
                if (t != selected && !onTab(t)) open(a, t)
            })
        }
        return row
    }

    /** Switch to the screen of [t] in place of [a], without an animation, so it feels like a tab. */
    private fun open(a: Activity, t: Tab) {
        val cls = if (t == Tab.SETUP) SetupActivity::class.java else MoreActivity::class.java
        a.startActivity(Intent(a, cls).putExtra(EXTRA_TAB, t.name).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        a.finish()
        @Suppress("DEPRECATION") a.overridePendingTransition(0, 0)
    }

    fun from(i: Intent, default: Tab): Tab = i.getStringExtra(EXTRA_TAB)?.let { runCatching { Tab.valueOf(it) }.getOrNull() } ?: default
}
