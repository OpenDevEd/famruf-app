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

    companion object {
        private const val REQ_LOCATION = 30
        private const val MIN_RADIUS_M = 20.0
    }

    private lateinit var map: MapView
    private lateinit var info: TextView
    private val drawn = mutableListOf<Overlay>()
    private var me: Location? = null
    private var lastSent = 0L
    private var fitted = false
    private var ticker: Job? = null
    private var askButton: Button? = null
    private var lastAsk = 0L
    private val dp get() = resources.displayMetrics.density
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val callback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            val loc = r.lastLocation ?: return
            me = loc
            if (!OutingService.running) Positions.addOwn(this@MapActivity, loc)
            draw()
            // During an outing the service sends; here only while the screen is open without one.
            if (!OutingService.running && System.currentTimeMillis() - lastSent >= Positions.PERIOD_S * 1000 - 2000) {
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
        map = object : MapView(this) {
            override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean =
                oneFingerZoom(ev) || super.dispatchTouchEvent(ev)
        }.apply {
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
        root.addView(round(R.drawable.ic_back, "Zurück", c(R.color.page), 56) { leave() },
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
        }.also { askButton = it }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(52), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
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
        ticker = lifecycleScope.launch {
            while (true) {
                delay(3000)
                draw()
            }
        }
    }

    override fun onPause() {
        ticker?.cancel()
        fused.removeLocationUpdates(callback)
        map.onPause()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    /** ← (and the system back): this phone leaves the map (and the outing), back to the home screen. */
    private fun leave() {
        // Leaving the map leaves the outing (only for this phone); the others carry on.
        if (OutingService.running || Locator.outingActive(this)) OutingService.leave(this)
        else lifecycleScope.launch(Dispatchers.IO) { runCatching { Positions.sendLeave(this@MapActivity) } }
        finish()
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

    private data class Point(val label: String, val p: GeoPoint, val acc: Double, val color: Int, val id: String,
                             val bearing: Float? = null, val speed: Float? = null)

    private fun points(): List<Point> {
        val list = mutableListOf<Point>()
        // The Omatelefon is on the map unless she has left the outing.
        if (!Locator.omaLeft(this)) Locator.last(this)?.let { f ->
            val lat = f["lat"]?.toDoubleOrNull(); val lon = f["lon"]?.toDoubleOrNull()
            if (lat != null && lon != null) list += Point(omaName(), GeoPoint(lat, lon), f["acc"]?.toDoubleOrNull() ?: 0.0,
                Color.rgb(27, 94, 32), Positions.OMA,
                f["bearing"]?.toFloatOrNull(), f["speed"]?.toFloatOrNull())
        }
        me?.let { list += Point("Ich", GeoPoint(it.latitude, it.longitude), it.accuracy.toDouble(), Color.rgb(21, 101, 192), Positions.OWN,
            Positions.motion(it)["bearing"]?.toFloatOrNull(), Positions.motion(it)["speed"]?.toFloatOrNull()) }
        Positions.recent(this).forEach {
            list += Point(it.name.ifBlank { "Familie" }, GeoPoint(it.lat, it.lon), it.acc, Color.rgb(230, 81, 0), it.id, it.bearing, it.speed)
        }
        return list
    }

    /** What Oma entered as the name on her phone (from her last location answer or status), else „Omatelefon“. */
    private fun omaName() = Locator.last(this)?.get("name")?.takeIf { it.isNotBlank() }
        ?: PhoneStatus.fields(this)?.get("name")?.takeIf { it.isNotBlank() } ?: "Omatelefon"

    private fun draw() {
        val now = System.currentTimeMillis()
        val others = Positions.recent(this)
        askButton?.text = if (Locator.outingActive(this)) "Ausflug bis ${Locator.timeOf(Locator.outingUntil(this))}" else "Ausflug: ${omaName()} verfolgen"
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
        val tracks = Positions.tracks(this)
        for (pt in points()) {
            // The last 30 minutes as a line in the person's colour.
            val tr = tracks[pt.id].orEmpty()
            if (tr.size >= 2) drawn += org.osmdroid.views.overlay.Polyline(map).apply {
                setPoints(tr.map { GeoPoint(it.lat, it.lon) } + pt.p)
                outlinePaint.color = pt.color
                outlinePaint.strokeWidth = 5 * dp
                outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
                setOnClickListener { _, _, _ -> false }
            }
            if (pt.acc > 0) drawn += Polygon(map).apply {
                points = Polygon.pointsAsCircle(pt.p, pt.acc)
                fillPaint.color = Color.argb(40, Color.red(pt.color), Color.green(pt.color), Color.blue(pt.color))
                outlinePaint.color = pt.color
                outlinePaint.strokeWidth = 2 * dp
                setOnClickListener { _, _, _ -> false }
            }
            val kmh = pt.speed?.let { " · ${Math.round(it * 3.6)} km/h" } ?: ""
            drawn += Label(pt.label + kmh, pt.p, pt.color, pt.bearing)
            drawn += Marker(map).apply {
                setOnMarkerClickListener { _, _ -> fit(listOf(pt)); true }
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

    /**
     * Zoom so that every accuracy circle is in view; asks nobody. Each circle
     * counts as at least [MIN_RADIUS_M] metres, so the map never zooms in
     * closer than that.
     */
    private fun fitAll() = fit(points())

    /** Zoom to these circles (a tapped pin: just one), each at least [MIN_RADIUS_M]. */
    private fun fit(pts: List<Point>) {
        if (pts.isEmpty()) { Actions.toast(this, "Noch keine Standorte"); return }
        var north = -90.0; var south = 90.0; var east = -180.0; var west = 180.0
        for (pt in pts) {
            val r = maxOf(pt.acc, MIN_RADIUS_M)
            val dLat = r / 111_320.0
            val dLon = r / (111_320.0 * Math.cos(Math.toRadians(pt.p.latitude)).coerceAtLeast(0.01))
            north = maxOf(north, pt.p.latitude + dLat); south = minOf(south, pt.p.latitude - dLat)
            east = maxOf(east, pt.p.longitude + dLon); west = minOf(west, pt.p.longitude - dLon)
        }
        map.post { map.zoomToBoundingBox(BoundingBox(north, east, south, west), true, px(56)) }
    }

    /** An outing request: the first shows one notice on the Omatelefon, then none for 4 hours. */
    private fun askOma(quiet: Boolean = false) {
        lastAsk = System.currentTimeMillis()
        val first = !Locator.outingActive(this)
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Locator.request(this@MapActivity, outing = true) }.onFailure { DiagLog.e("Location request failed", it) }.isSuccess
            }
            // The outing runs in a service, also when the app is in the background; „Beenden“ in its notification.
            if (ok && !OutingService.running) OutingService.start(this@MapActivity)
            if (!quiet) Actions.toast(this@MapActivity, when {
                !ok -> "${omaName()} nicht erreichbar"
                first -> "Ausflug gestartet: ${omaName()} bekommt einen Hinweis. ${Locator.OUTING_H} Stunden lang wird es " +
                    "alle ${Locator.OUTING_EVERY_MIN} min gefragt, auch im Hintergrund. Beenden in der Mitteilung."
                else -> "${omaName()} wird gefragt …"
            })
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

    // One-finger zoom (0.0.42): tap, then tap again and hold, and slide: down zooms in, up zooms out.
    // A second tap without sliding zooms in one step, as a double tap does.
    private var lastUpAt = 0L
    private var lastUpX = 0f
    private var lastUpY = 0f
    private var zooming = false
    private var zoomStartY = 0f
    private var zoomStart = 0.0
    private var zoomMoved = false

    private fun oneFingerZoom(ev: android.view.MotionEvent): Boolean {
        if (ev.pointerCount > 1) { zooming = false; return false }
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                val near = Math.hypot((ev.x - lastUpX).toDouble(), (ev.y - lastUpY).toDouble()) < 48 * dp
                if (ev.eventTime - lastUpAt < 300 && near) {
                    zooming = true; zoomMoved = false; zoomStartY = ev.y; zoomStart = map.zoomLevelDouble
                    return true
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> if (zooming) {
                val dy = ev.y - zoomStartY
                if (Math.abs(dy) > 8 * dp) zoomMoved = true
                if (zoomMoved) map.controller.setZoom((zoomStart + dy / (120 * dp))
                    .coerceIn(map.minZoomLevel, map.maxZoomLevel))
                return true
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (zooming) {
                    zooming = false; lastUpAt = 0
                    if (!zoomMoved) map.controller.zoomIn()
                    return true
                }
                lastUpAt = ev.eventTime; lastUpX = ev.x; lastUpY = ev.y
            }
            android.view.MotionEvent.ACTION_CANCEL -> zooming = false
        }
        return false
    }

    /** A name that is always shown above the marker (0.0.42), not only when tapped. */
    private inner class Label(val text: String, val p: GeoPoint, val color: Int, val bearing: Float? = null) : Overlay() {
        private val arrow = android.graphics.Path().apply {
            moveTo(0f, -16 * dp); lineTo(10 * dp, 10 * dp); lineTo(0f, 4 * dp); lineTo(-10 * dp, 10 * dp); close()
        }
        private val arrowFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val arrowEdge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE; style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * dp
        }
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 15 * dp; this.color = Color.WHITE; typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        private val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val pt = android.graphics.Point()

        override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
            if (shadow) return
            mapView.projection.toPixels(p, pt)
            val w = paint.measureText(text)
            val padX = 8 * dp; val padY = 5 * dp
            val bottom = pt.y - 44 * dp // above the marker pin
            val top = bottom - paint.textSize - 2 * padY
            val rect = android.graphics.RectF(pt.x - w / 2 - padX, top, pt.x + w / 2 + padX, bottom)
            canvas.drawRoundRect(rect, 8 * dp, 8 * dp, bg)
            canvas.drawText(text, pt.x - w / 2, bottom - padY - paint.descent(), paint)
            // Direction of travel: an arrow at the position, pointing the way (0° = north; the map is not rotated).
            if (bearing != null) {
                canvas.save()
                canvas.translate(pt.x.toFloat(), pt.y.toFloat())
                canvas.rotate(bearing)
                canvas.drawPath(arrow, arrowFill)
                canvas.drawPath(arrow, arrowEdge)
                canvas.restore()
            }
        }
    }

    private fun c(id: Int) = ContextCompat.getColor(this, id)

    private fun px(v: Int) = (v * dp).toInt()
}
