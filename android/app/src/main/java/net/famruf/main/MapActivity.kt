package net.famruf.main

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon

/**
 * „Wo ist …?“ on the family phone (0.0.39), opened by the map icon on the
 * home screen. The whole screen is a map (OpenStreetMap) with the
 * Omatelefon's last known position and its accuracy; ← at the top left
 * (back to the home screen), a round call button at the bottom right, and
 * a round button at the bottom left that asks the Omatelefon again (which
 * shows a notice there).
 * Map tiles are loaded from OpenStreetMap, so its servers see which area
 * is looked at; the position itself never leaves the phone.
 */
class MapActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private var marker: Marker? = null
    private var circle: Polygon? = null
    private var shownFix = -1L
    private var ticker: Job? = null
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().apply {
            userAgentValue = BuildConfig.APPLICATION_ID
            osmdroidBasePath = java.io.File(filesDir, "osmdroid")
            osmdroidTileCache = java.io.File(cacheDir, "osmdroid-tiles")
        }
        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(16.0)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
        }
        info = TextView(this).apply {
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.banner_text))
            setPadding(px(14), px(10), px(14), px(10))
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp
                setColor(ContextCompat.getColor(context, R.color.page))
                setStroke(px(2), ContextCompat.getColor(context, R.color.box_stroke))
            }
            setTextColor(ContextCompat.getColor(context, R.color.pill_text))
            setTextIsSelectable(true)
        }
        val root = FrameLayout(this).apply { fitsSystemWindows = true }
        root.addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Top: ← (left, back to the home screen), then the text.
        root.addView(round(R.drawable.ic_back, "Zurück", ContextCompat.getColor(this, R.color.page), 56) { finish() },
            FrameLayout.LayoutParams(px(56), px(56), Gravity.TOP or Gravity.START).apply { setMargins(px(12), px(12), 0, 0) })
        root.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START).apply { setMargins(px(80), px(12), px(12), 0) })
        // Bottom: ask again (left), call (right).
        root.addView(round(R.drawable.ic_update_location, "Standort neu abfragen", ContextCompat.getColor(this, R.color.page), 64) { ask() },
            FrameLayout.LayoutParams(px(64), px(64), Gravity.BOTTOM or Gravity.START).apply { setMargins(px(20), 0, 0, px(38)) })
        root.addView(round(R.drawable.ic_call, "Anrufen", Color.rgb(27, 94, 32), 84, white = true) { Actions.call(this) },
            FrameLayout.LayoutParams(px(84), px(84), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(20), px(28)) })
        setContentView(root)
        show()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        ticker = lifecycleScope.launch { while (true) { delay(2000); show() } }
    }

    override fun onPause() {
        ticker?.cancel()
        map.onPause()
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Actions.REQ_CALL_MIC &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) Actions.call(this)
    }

    /** Text from [Locator.shown]; the marker moves only when a new position arrives. */
    private fun show() {
        val shown = Locator.shown(this)
        info.text = shown.lineSequence().filter { !it.startsWith("Antwort") }.joinToString("\n") +
            if (Locator.last(this)?.get("lat") == null) "\nUnten links: neu abfragen" else ""
        val f = Locator.last(this) ?: return
        val lat = f["lat"]?.toDoubleOrNull() ?: return
        val lon = f["lon"]?.toDoubleOrNull() ?: return
        val fix = f["fixAt"]?.toLongOrNull() ?: 0
        if (fix == shownFix) return
        shownFix = fix
        val p = GeoPoint(lat, lon)
        marker?.let { map.overlays.remove(it) }
        circle?.let { map.overlays.remove(it) }
        val acc = f["acc"]?.toDoubleOrNull() ?: 0.0
        if (acc > 0) circle = Polygon(map).apply {
            points = Polygon.pointsAsCircle(p, acc)
            fillPaint.color = Color.argb(50, 27, 94, 32)
            outlinePaint.color = Color.rgb(27, 94, 32)
            outlinePaint.strokeWidth = 2 * dp
            setOnClickListener { _, _, _ -> false }
        }.also { map.overlays.add(it) }
        marker = Marker(map).apply {
            position = p
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = PhoneStatus.fields(this@MapActivity)?.get("name")?.takeIf { it.isNotBlank() } ?: "Omatelefon"
        }.also { map.overlays.add(it) }
        map.controller.setCenter(p)
        map.invalidate()
    }

    private fun ask() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Locator.request(this@MapActivity) }.onFailure { DiagLog.e("Location request failed", it) }.isSuccess
            }
            Actions.toast(this@MapActivity, if (ok) "Omatelefon wird gefragt … (es zeigt dort einen Hinweis)" else "Omatelefon nicht erreichbar")
            show()
        }
    }

    private fun round(res: Int, desc: String, fill: Int, sizeDp: Int, white: Boolean = false, onClick: () -> Unit) =
        ImageButton(this).apply {
            setImageResource(res)
            if (white) setColorFilter(Color.WHITE)
            contentDescription = desc
            tooltipText = desc
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(sizeDp / 4), px(sizeDp / 4), px(sizeDp / 4), px(sizeDp / 4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(px(2), ContextCompat.getColor(context, R.color.box_stroke))
            }
            elevation = 6 * dp
            setOnClickListener { onClick() }
        }

    private fun px(v: Int) = (v * dp).toInt()
}
