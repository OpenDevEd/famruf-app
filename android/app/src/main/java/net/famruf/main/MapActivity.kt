package net.famruf.main

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.os.Bundle
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon

/**
 * The map (0.0.39–0.0.41), opened by the map icon on the family home.
 *
 * - Shows the Omatelefon's latest known position, this phone („Ich“), and
 *   every other family phone that has the map open.
 * - Being on this screen is the consent: while it is open, this phone
 *   sends its position to the other family phones every 30 s, without a
 *   notice on theirs ([Positions]); it stops when the screen is left.
 * - „Omatelefon fragen“ asks the Omatelefon for a fresh position; she is
 *   never on this screen, so she gets a notice as before ([Locator]).
 * - Bottom left: zoom so that every known position is in view (no request).
 *   Bottom right: call. Top left: ← back to the home screen.
 * Map tiles come from OpenStreetMap; its servers see which area is viewed.
 */
class MapActivity : AppCompatActivity() {

    companion object { private const val REQ_LOCATION = 30 }

    private lateinit var map: MapView
    private lateinit var info: TextView
    private val drawn = mutableListOf<Overlay>()
    private var me: Location? = null
    private var lastSent = 0L
    private var fitted = false
    private var ticker: Job? = null
    private val dp get() = resources.displayMetrics.density
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val callback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            val loc = r.lastLocation ?: return
            me = loc
            draw()
            if (System.currentTimeMillis() - lastSent >= Positions.PERIOD_S * 1000 - 2000) {
                lastSent = System.currentTimeMillis()
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { Positions.send(this@MapActivity, loc) }.onFailure { DiagLog.w("Position not sent: ${it.message}") }
                }
            }
        }
    }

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
            controller.setZoom(15.0)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
        }
        info = TextView(this).apply {
            textSize = 15f
            setTextColor(c(R.color.pill_text))
            setPadding(px(12), px(8), px(12), px(8))
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp; setColor(c(R.color.page)); setStroke(px(2), c(R.color.box_stroke))
            }
        }
        val root = FrameLayout(this).apply { fitsSystemWindows = true }
        root.addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(round(R.drawable.ic_back, "Zurück", c(R.color.page), 56) { finish() },
            FrameLayout.LayoutParams(px(56), px(56), Gravity.TOP or Gravity.START).apply { setMargins(px(12), px(12), 0, 0) })
        root.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START).apply { setMargins(px(80), px(12), px(12), 0) })
        root.addView(round(R.drawable.ic_update_location, "Alle zeigen", c(R.color.page), 64) { fitAll() },
            FrameLayout.LayoutParams(px(64), px(64), Gravity.BOTTOM or Gravity.START).apply { setMargins(px(20), 0, 0, px(38)) })
        root.addView(Button(this).apply {
            text = "Omatelefon fragen"; isAllCaps = false; textSize = 16f
            setTextColor(c(R.color.pill_text))
            background = GradientDrawable().apply {
                cornerRadius = 100 * dp; setColor(c(R.color.page)); setStroke(px(2), c(R.color.pill_text))
            }
            setPadding(px(18), 0, px(18), 0)
            elevation = 6 * dp
            setOnClickListener { askOma() }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(52), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { setMargins(0, 0, 0, px(44)) })
        root.addView(round(R.drawable.ic_call, "Anrufen", Color.rgb(27, 94, 32), 84, white = true) { Actions.call(this) },
            FrameLayout.LayoutParams(px(84), px(84), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(20), px(28)) })
        setContentView(root)
        if (!Locator.hasForeground(this)) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
        draw()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        startOwnLocation()
        ticker = lifecycleScope.launch { while (true) { delay(3000); draw() } }
    }

    override fun onPause() {
        ticker?.cancel()
        fused.removeLocationUpdates(callback)
        map.onPause()
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) startOwnLocation()
        if (requestCode == Actions.REQ_CALL_MIC &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) Actions.call(this)
    }

    @SuppressLint("MissingPermission")
    private fun startOwnLocation() {
        if (!Locator.hasForeground(this)) return
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10_000).setMinUpdateIntervalMillis(5_000).build()
        runCatching { fused.requestLocationUpdates(req, callback, Looper.getMainLooper()) }
            .onFailure { DiagLog.w("Own location not available: ${it.message}") }
    }

    private data class Point(val label: String, val p: GeoPoint, val acc: Double, val color: Int)

    private fun points(): List<Point> {
        val list = mutableListOf<Point>()
        Locator.last(this)?.let { f ->
            val lat = f["lat"]?.toDoubleOrNull(); val lon = f["lon"]?.toDoubleOrNull()
            if (lat != null && lon != null) list += Point(omaName(), GeoPoint(lat, lon), f["acc"]?.toDoubleOrNull() ?: 0.0,
                Color.rgb(27, 94, 32))
        }
        me?.let { list += Point("Ich", GeoPoint(it.latitude, it.longitude), it.accuracy.toDouble(), Color.rgb(21, 101, 192)) }
        Positions.recent(this).forEach {
            list += Point(it.name.ifBlank { "Familie" }, GeoPoint(it.lat, it.lon), it.acc, Color.rgb(230, 81, 0))
        }
        return list
    }

    private fun omaName() = PhoneStatus.fields(this)?.get("name")?.takeIf { it.isNotBlank() } ?: "Omatelefon"

    private fun draw() {
        val now = System.currentTimeMillis()
        val others = Positions.recent(this)
        info.text = buildString {
            append(Locator.shown(this@MapActivity).lineSequence()
                .filter { it.startsWith("Standort") || it.startsWith("Plus Code") }.joinToString("\n"))
            append("\nAuf der Karte: ")
            append((listOfNotNull(if (me != null) "Ich" else null) + others.map {
                "${it.name.ifBlank { "Familie" }} (${(now - it.at) / 60_000} min)"
            }).ifEmpty { listOf("—") }.joinToString(", "))
        }
        drawn.forEach { map.overlays.remove(it) }
        drawn.clear()
        for (pt in points()) {
            if (pt.acc > 0) drawn += Polygon(map).apply {
                points = Polygon.pointsAsCircle(pt.p, pt.acc)
                fillPaint.color = Color.argb(40, Color.red(pt.color), Color.green(pt.color), Color.blue(pt.color))
                outlinePaint.color = pt.color
                outlinePaint.strokeWidth = 2 * dp
                setOnClickListener { _, _, _ -> false }
            }
            drawn += Marker(map).apply {
                position = pt.p
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = pt.label
                icon = ContextCompat.getDrawable(this@MapActivity, org.osmdroid.library.R.drawable.marker_default)
                    ?.mutate()?.apply { setTint(pt.color) }
            }
        }
        map.overlays.addAll(drawn)
        map.invalidate()
        if (!fitted && points().isNotEmpty()) { fitted = true; fitAll() }
    }

    /** Zoom so that every known position is in view; asks nobody. */
    private fun fitAll() {
        val pts = points().map { it.p }
        when {
            pts.isEmpty() -> Actions.toast(this, "Noch keine Standorte")
            pts.size == 1 -> { map.controller.setZoom(16.0); map.controller.setCenter(pts[0]) }
            else -> map.post {
                map.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts).increaseByScale(1.4f), true, px(48))
            }
        }
    }

    private fun askOma() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Locator.request(this@MapActivity) }.onFailure { DiagLog.e("Location request failed", it) }.isSuccess
            }
            Actions.toast(this@MapActivity, if (ok) "Omatelefon wird gefragt … (es zeigt dort einen Hinweis)" else "Omatelefon nicht erreichbar")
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
                shape = GradientDrawable.OVAL; setColor(fill); setStroke(px(2), c(R.color.box_stroke))
            }
            elevation = 6 * dp
            setOnClickListener { onClick() }
        }

    private fun c(id: Int) = ContextCompat.getColor(this, id)

    private fun px(v: Int) = (v * dp).toInt()
}
