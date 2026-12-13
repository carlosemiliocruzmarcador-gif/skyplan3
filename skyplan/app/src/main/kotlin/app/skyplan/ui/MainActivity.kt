package app.skyplan.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import app.skyplan.AppGraph
import app.skyplan.SdkDrivers
import app.skyplan.core.camera.CameraProfile
import app.skyplan.core.camera.DriverKind
import app.skyplan.core.camera.DroneModel
import app.skyplan.core.drone.*
import app.skyplan.core.io.FeatureKind
import app.skyplan.core.io.GeoImport
import app.skyplan.core.model.LatLng
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.model.PolygonUtils
import app.skyplan.core.model.Vec2
import app.skyplan.core.offline.SrtmDownloader
import app.skyplan.core.offline.TilePlanner
import app.skyplan.core.planner.*
import app.skyplan.core.terrain.ElevationProvider
import app.skyplan.map.MapSurface
import app.skyplan.map.createMapSurface
import app.skyplan.platform.DemSetup
import app.skyplan.platform.MyLocation
import app.skyplan.platform.PhoneBattery
import app.skyplan.wpml.WpmlDroneProfile
import app.skyplan.wpml.WpmlExportController
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pantalla de planificación (horizontal, mapa a pantalla completa): panel de estadísticas, parámetros de la misión,
 * barra de estado con las baterías, herramientas del mapa y acciones. La ruta se recalcula sola al tocar el mapa
 * o cambiar cualquier parámetro.
 */
class MainActivity : Activity() {
    private lateinit var map: MapSurface
    private val pts = ArrayList<LatLng>()
    private var takeoff: LatLng? = null
    private var settingTakeoff = false
    private var plan: FlightPlan? = null
    private var planSeq = 0
    private val handler = Handler(Looper.getMainLooper())
    private val planRunnable = Runnable { planNow() }
    private lateinit var phone: PhoneBattery

    // ---- parámetros de la misión
    /** Cada sabor abre con un dron que ese APK sí puede volar (msdk4 → Mavic 2 Enterprise, msdk5 → Mini 4 Pro, fly → Mavic 3). */
    private var model: DroneModel = DroneModel.values().firstOrNull { SdkDrivers.supports(it.driver) } ?: DroneModel.MAVIC_3
    private var cameraIdx = 0
    private var customCamera: CameraProfile? = null
    private var patternIdx = 0                     // 0 normal 2D · 1 doble 3D · 2 corredor · 3 órbita
    private var altIsGsd = false
    private var altValue = 60.0
    private var pitchDeg: Double? = null           // null = automático
    private var headingDeg: Double? = null         // null = óptimo
    private var frontPct = 75.0
    private var sidePct = 75.0
    private var speedOverride: Double? = null
    private var maxMinutes = 17.0
    private var corridorWidthM = 60.0
    private var orbitRadiusM = 40.0
    private var subjectHeightM = 0.0
    private var useDem = false
    private var everyWp = false
    private var simulate = false
    private var satellite = true
    private var demCache: ElevationProvider? = null

    // ---- vistas
    private lateinit var statsTv: TextView
    private lateinit var msgTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var attributionTv: TextView
    private lateinit var takeoffChip: TextView
    private lateinit var tType: TextView; private lateinit var tAlt: TextView; private lateinit var tPitch: TextView; private lateinit var tHeading: TextView
    private lateinit var tOverlap: TextView; private lateinit var tSpeed: TextView; private lateinit var tTime: TextView; private lateinit var tOffset: TextView

    private val patternNames = listOf("Normal (cuadrícula 2D)", "Doble cuadrícula 3D", "Corredor (eje)", "Órbita")
    private val patternShort = listOf("Normal", "Doble 3D", "Corredor", "Órbita")
    private fun camera(): CameraProfile = customCamera ?: model.cameras[cameraIdx.coerceIn(0, model.cameras.lastIndex)]
    private fun f(fmt: String, vararg a: Any?) = String.format(Locale.ROOT, fmt, *a)

    // ================================================================== construcción de la interfaz
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        map = createMapSurface(this)
        map.setOnTap { onMapTap(it) }
        phone = PhoneBattery(this) { _, _ -> refreshStatus() }

        val root = FrameLayout(this)
        root.addView(map.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(buildStatsPanel(), lp(dp(176), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START, dp(6), dp(6), 0, 0))
        root.addView(buildParamsPanel(), lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START, dp(188), dp(6), 0, 0))
        root.addView(buildBottomBar(), lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START, dp(6), 0, 0, dp(6)))
        root.addView(buildRightColumn(), lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL, 0, 0, dp(6), 0))
        msgTv = TextView(this).apply { textSize = 11f; setTextColor(Color.WHITE); background = panelBg(); setPadding(dp(8), dp(4), dp(8), dp(4)); maxLines = 4; visibility = View.GONE }
        root.addView(msgTv, lp(dp(330), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START, dp(372), 0, 0, dp(6)))
        attributionTv = TextView(this).apply { textSize = 9f; setTextColor(Color.WHITE); setShadowLayer(3f, 0f, 0f, Color.BLACK); setPadding(dp(4), 0, dp(4), 0) }
        root.addView(attributionTv, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END, 0, 0, dp(60), 0))
        setContentView(root)

        map.setSatellite(satellite); attributionTv.text = map.attribution
        registerShortcuts(); applyLaunchIntent(intent)
        refreshTiles(); refreshStatus(); showStats(null)
        say("Toca el mapa para marcar los vértices del área (mínimo 3). La ruta se calcula sola.")
    }

    private fun lp(w: Int, h: Int, g: Int, l: Int, t: Int, r: Int, b: Int) = FrameLayout.LayoutParams(w, h, g).apply { setMargins(l, t, r, b) }

    private fun panelBg() = GradientDrawable().apply { setColor(0xCC1B1B1B.toInt()); cornerRadius = dp(10).toFloat() }

    private fun buildStatsPanel(): View {
        statsTv = TextView(this).apply { textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(Color.WHITE) }
        return LinearLayout(this).apply { background = panelBg(); setPadding(dp(8), dp(6), dp(8), dp(6)); addView(statsTv) }
    }

    private fun tile(caption: String, onClick: () -> Unit): Pair<View, TextView> {
        val cap = TextView(this).apply { text = caption; textSize = 9f; setTextColor(0xFFB8B8B8.toInt()); gravity = Gravity.CENTER }
        val v = TextView(this).apply { textSize = 12f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxLines = 2 }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4)); addView(cap); addView(v)
            setOnClickListener { onClick() }
        }
        return box to v
    }

    private fun buildParamsPanel(): View {
        val (b1, v1) = tile("Tipo de misión") { pickPattern() }; tType = v1
        val (b2, v2) = tile("Altitud") { pickAltitude() }; tAlt = v2
        val (b3, v3) = tile("Ángulo de cámara") { pickPitch() }; tPitch = v3
        val (b4, v4) = tile("Rotación") { pickHeading() }; tHeading = v4
        val (b5, v5) = tile("Superposición") { pickOverlap() }; tOverlap = v5
        val (b6, v6) = tile("Velocidad") { pickSpeed() }; tSpeed = v6
        val (b7, v7) = tile("Tiempo máx.") { pickTime() }; tTime = v7
        val (b8, v8) = tile("Desplazamiento") { pickOffset() }; tOffset = v8
        fun rowOf(vararg v: View) = LinearLayout(this).apply { v.forEach { addView(it, LinearLayout.LayoutParams(dp(86), ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        statusTv = TextView(this).apply { textSize = 11f; setTextColor(Color.WHITE); setPadding(dp(6), dp(3), dp(6), dp(1)) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = panelBg(); setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(rowOf(b1, b2, b3, b4)); addView(rowOf(b5, b6, b7, b8)); addView(statusTv)
        }
    }

    private fun chip(text: String, highlight: Boolean = false, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(if (highlight) 0xE6E65100.toInt() else 0xCC1B1B1B.toInt()); cornerRadius = dp(10).toFloat() }
        setPadding(dp(8), dp(4), dp(8), dp(4)); minWidth = dp(58); minHeight = dp(46)
        setOnClickListener { onClick() }
    }

    private fun buildBottomBar(): View = LinearLayout(this).apply {
        fun add(v: View) = addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(4) })
        add(chip("🔍\nBuscar") { searchDialog() })
        add(chip("🗺\nMapa base") { satellite = !satellite; map.setSatellite(satellite); attributionTv.text = map.attribution })
        add(chip("📍\nSeguir") { follow() })
        takeoffChip = chip("📌\nDespegue") { settingTakeoff = !settingTakeoff; updateTakeoffChip(); if (settingTakeoff) say("Toca el mapa para fijar el punto de despegue.") }
        add(takeoffChip)
        add(chip("⛰\nElevación") { pickDem() })
    }

    private fun buildRightColumn(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        fun add(v: View) = addView(v, LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        add(chip("↶\nDeshacer") { if (pts.isNotEmpty()) { pts.removeAt(pts.lastIndex); redrawGeometry(); schedulePlan() } })
        add(chip("🗑\nLimpiar") { clearAll() })
        add(chip("📂\nImportar") { pick(REQ_GEO) })
        add(chip("⚙\nMás") { moreMenu() })
        add(chip("▶\nVolar", highlight = true) { fly() })
    }

    private fun updateTakeoffChip() {
        takeoffChip.background = GradientDrawable().apply { setColor(if (settingTakeoff) 0xE6E65100.toInt() else 0xCC1B1B1B.toInt()); cornerRadius = dp(10).toFloat() }
    }

    // ================================================================== estado visible
    private fun say(text: String?) { if (text.isNullOrBlank()) msgTv.visibility = View.GONE else { msgTv.text = text; msgTv.visibility = View.VISIBLE } }

    private fun refreshStatus() {
        if (!::statusTv.isInitialized) return
        val ph = phone.percent
        val phoneTxt = if (ph >= 0) "📱 $ph%${if (phone.charging) "⚡" else ""}" else "📱 —"
        val hint = if (SdkDrivers.flavorName == "fly") "Dron: modo KMZ (sin telemetría)" else "Dron: se conecta en ▶ Volar"
        statusTv.text = "$phoneTxt   🚁 —   🎮 —   🛰 —   $hint"
        statusTv.setTextColor(if (ph in 0..19 && !phone.charging) Color.rgb(255, 110, 110) else Color.WHITE)
    }

    private fun pitchLabel(): String = when (val p = pitchDeg) {
        null -> "Auto"
        -90.0 -> "-90° nadir"
        -45.0 -> "-45° oblicuo"
        0.0 -> "0° horizontal"
        else -> f("%+.0f°", p) + if (p > 0) " ↑" else ""
    }

    private fun refreshTiles() {
        tType.text = patternShort[patternIdx]
        tAlt.text = if (altIsGsd) f("%.1f cm/px", altValue) else f("%.0f m", altValue)
        tPitch.text = pitchLabel()
        tHeading.text = headingDeg?.let { f("%.0f°", it) } ?: "Auto"
        tOverlap.text = f("%.0f/%.0f", frontPct, sidePct)
        tSpeed.text = speedOverride?.let { f("%.1f m/s", it) } ?: plan?.stats?.let { f("%.1f m/s", it.cruiseSpeedMps) } ?: "Auto"
        tTime.text = f("%d:%02d", maxMinutes.toInt(), ((maxMinutes % 1.0) * 60).toInt())
        tOffset.text = f("%.0f m", AppGraph.heightOffsetM)
    }

    private fun showStats(p: FlightPlan?) {
        val areaHa = when {
            pts.isEmpty() -> null
            patternIdx == 2 -> corridorWidthM * PolygonUtils.lengthM(pts) / 10_000.0
            patternIdx == 3 -> PI * orbitRadiusM * orbitRadiusM / 10_000.0
            else -> PolygonUtils.areaM2(pts) / 10_000.0
        }
        val s = p?.stats
        fun line(label: String, v: String) = label.padEnd(11) + v.padStart(10)
        statsTv.text = listOf(
            line("Área", areaHa?.let { f("%.2f ha", it) } ?: "—"),
            line("Distancia", s?.let { f("%.2f km", it.totalDistanceM / 1000) } ?: "—"),
            line("Velocidad", s?.let { f("%.1f m/s", it.cruiseSpeedMps) } ?: "—"),
            line("Duración", s?.let { f("%dm %02ds", (it.durationS / 60).toInt(), (it.durationS % 60).toInt()) } ?: "—"),
            line("Baterías", s?.batteriesNeeded?.toString() ?: "—"),
            line("Imágenes", s?.photoCount?.toString() ?: "—"),
            line("Puntos", s?.waypointCount?.toString() ?: "—"),
            line("Almacen.", s?.let { f("%.2f GB", it.photoCount * camera().megapixels * 0.45 / 1024.0) } ?: "—"),
        ).joinToString("\n")
    }

    // ================================================================== mapa
    private fun onMapTap(p: LatLng) {
        if (settingTakeoff) {
            takeoff = p; settingTakeoff = false; updateTakeoffChip(); map.showMarker("takeoff", p, "Despegue"); schedulePlan(); return
        }
        if (patternIdx == 3) { pts.clear(); pts += p } else pts += p
        redrawGeometry(); schedulePlan()
    }

    private fun circle(c: LatLng?, r: Double): List<LatLng> {
        if (c == null) return emptyList()
        val proj = LocalProjection(c)
        return (0 until 48).map { i -> val a = 2 * PI * i / 48; proj.toLatLng(Vec2(r * sin(a), r * cos(a))) }
    }

    private fun redrawGeometry() {
        map.showVertices(pts)
        when (patternIdx) {
            3 -> map.showPolygon(circle(pts.firstOrNull(), orbitRadiusM), true)
            2 -> map.showPolygon(pts, false)
            else -> map.showPolygon(pts, true)
        }
    }

    private fun clearAll() {
        pts.clear(); takeoff = null; plan = null; planSeq++
        map.showVertices(emptyList()); map.showPolygon(emptyList(), true); map.showRoute(emptyList()); map.showShots(emptyList())
        map.showMarker("takeoff", null, ""); showStats(null); refreshTiles()
        say("Toca el mapa para marcar los vértices del área (mínimo 3).")
    }

    private fun follow() {
        if (!MyLocation.hasPermission(this)) { MyLocation.request(this, REQ_LOC); return }
        val p = MyLocation.last(this)
        if (p == null) say("No hay posición del celular todavía: activa el GPS y espera unos segundos.") else map.centerOn(p, 17.0)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOC && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) follow()
    }

    // ================================================================== planificación automática
    private fun schedulePlan() { handler.removeCallbacks(planRunnable); handler.postDelayed(planRunnable, 350) }

    private fun planNow() {
        val need = when (patternIdx) { 2 -> 2; 3 -> 1; else -> 3 }
        if (pts.size < need) {
            plan = null; planSeq++; map.showRoute(emptyList()); map.showShots(emptyList()); showStats(null); refreshTiles()
            say("Toca el mapa para marcar ${if (patternIdx == 3) "el centro de la órbita" else "los vértices (mínimo $need)"}.")
            return
        }
        val warnings = ArrayList<String>()
        val params = try {
            SurveyParams(
                camera = camera(),
                altitude = if (altIsGsd) AltitudeSpec.Gsd.cm(altValue) else AltitudeSpec.Agl(altValue),
                frontOverlap = frontPct / 100.0, sideOverlap = sidePct / 100.0,
                pattern = if (patternIdx == 1) PatternType.GRID_3D else PatternType.GRID_2D,
                flightHeadingDeg = headingDeg, gimbalPitchDeg = pitchDeg, speedOverrideMps = speedOverride,
                shotMode = if (everyWp) ShotMode.AT_EVERY_WAYPOINT else ShotMode.DISTANCE_INTERVAL,
                takeoff = takeoff, elevation = if (useDem) dem(warnings) else null, batteryUsableMin = maxMinutes,
            )
        } catch (e: Exception) { say("Parámetros no válidos: ${e.message}"); return }
        if (useDem && params.elevation == null) warnings += "Elevación activada pero sin datos DEM: se vuela a altura plana."
        val points = ArrayList(pts); val seq = ++planSeq
        say("Calculando…")
        thread {
            try {
                val p = when (patternIdx) {
                    2 -> SurveyPlanner.planCorridor(points, corridorWidthM, params)
                    3 -> SurveyPlanner.planOrbit(points.first(), orbitRadiusM, params, subjectHeightM)
                    else -> SurveyPlanner.planArea(points, params)
                }
                AppGraph.ui { if (seq == planSeq) showPlan(p, warnings) }
            } catch (e: Exception) { AppGraph.ui { if (seq == planSeq) say("No se pudo planificar: ${e.message}") } }
        }
    }

    private fun dem(warnings: MutableList<String>): ElevationProvider? { if (demCache == null) demCache = DemSetup.provider(this, warnings); return demCache }

    private fun showPlan(p: FlightPlan, extra: List<String>) {
        plan = p
        val route = ArrayList<LatLng>()
        takeoff?.let { route += it }; p.waypoints.forEach { route += it.position }; takeoff?.let { route += it }
        map.showRoute(route)
        val stride = (p.shots.size / 4000).coerceAtLeast(1)
        map.showShots(p.shots.filterIndexed { i, _ -> i % stride == 0 }.map { it.position })
        showStats(p); refreshTiles()
        val s = p.stats
        val over = s.batteriesNeeded?.let { if (s.durationS / 60.0 > maxMinutes) "Necesita $it baterías (hasta ${f("%.0f", maxMinutes)} min cada una)." else null }
        say(listOfNotNull(f("GSD %.2f cm/px · huella %.0f×%.0f m · líneas cada %.0f m", s.gsdCm, s.footprintAcrossM, s.footprintAlongM, s.lineSpacingM), over)
            .plus((p.warnings + extra).map { "⚠ $it" }).take(4).joinToString("\n"))
    }

    // ================================================================== diálogos
    private fun choose(title: String, items: List<String>, checked: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(items.toTypedArray(), checked) { d, i -> d.dismiss(); onPick(i) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun form(title: String, views: List<View>, neutral: Pair<String, () -> Unit>? = null, onOk: () -> Unit) {
        val col = column().apply { setPadding(dp(16), dp(8), dp(16), 0); views.forEach { addView(it) } }
        val b = AlertDialog.Builder(this).setTitle(title).setView(col).setPositiveButton("Aceptar") { _, _ -> onOk() }.setNegativeButton("Cancelar", null)
        neutral?.let { (t, a) -> b.setNeutralButton(t) { _, _ -> a() } }
        b.show()
    }

    private fun changed() { refreshTiles(); schedulePlan() }

    private fun pickPattern() = choose("Tipo de misión", patternNames, patternIdx) { i ->
        patternIdx = i
        if (i == 3 && pts.size > 1) { val c = pts.first(); pts.clear(); pts += c }
        when (i) {
            2 -> { val w = field("Ancho (m)", f("%.0f", corridorWidthM)); form("Corredor: ancho a cubrir", listOf(label("Toca los vértices del eje del corredor."), w)) { corridorWidthM = w.num(60.0).coerceAtLeast(5.0); redrawGeometry(); changed() } }
            3 -> { val r = field("Radio (m)", f("%.0f", orbitRadiusM)); val h = field("Altura del sujeto (m)", f("%.0f", subjectHeightM))
                form("Órbita: toca el centro", listOf(label("Radio de la órbita"), r, label("Altura del sujeto sobre el suelo"), h)) {
                    orbitRadiusM = r.num(40.0).coerceAtLeast(5.0); subjectHeightM = h.num(0.0).coerceAtLeast(0.0); redrawGeometry(); changed() } }
        }
        redrawGeometry(); changed()
    }

    private fun pickAltitude() {
        val mode = spinner(listOf("Altura sobre el terreno (m)", "GSD objetivo (cm/px)")).apply { setSelection(if (altIsGsd) 1 else 0) }
        val v = field("valor", f("%.1f", altValue))
        form("Altitud", listOf(mode, v)) { altIsGsd = mode.selectedItemPosition == 1; altValue = v.num(altValue).coerceAtLeast(0.5); changed() }
    }

    private fun pickPitch() {
        val labels = listOf("Automático (nadir en 2D · 75° en 3D · hacia el sujeto en órbita)", "-90° · Nadir (mapeo del terreno)", "-45° · Oblicuo (fachadas, 3D)",
            "0° · Horizontal / normal a fachadas", "+30° · Hacia arriba", "Otro valor…")
        val values = listOf(null, -90.0, -45.0, 0.0, 30.0, Double.NaN)
        val cur = values.indexOfFirst { it == pitchDeg }.let { if (it < 0) 5 else it }
        choose("Ángulo de la cámara", labels, cur) { i ->
            val v = values[i]
            if (v != null && v.isNaN()) {
                val e = field("-90 a +60", pitchDeg?.let { f("%.0f", it) } ?: "-90", signed = true)
                form("Ángulo personalizado", listOf(label("Grados: -90 = nadir, 0 = horizontal, positivo = hacia arriba. El máximo hacia arriba depende del dron."), e)) {
                    pitchDeg = e.num(-90.0).coerceIn(-90.0, 60.0); changed() }
            } else { pitchDeg = v; changed() }
        }
    }

    private fun pickHeading() {
        val e = field("0–359", f("%.0f", headingDeg ?: 0.0))
        form("Rotación (rumbo de las líneas)", listOf(label("0° = norte, 90° = este. «Auto» elige el rumbo con menos líneas."), e),
            neutral = "Auto" to { headingDeg = null; changed() }) { headingDeg = ((e.num(0.0) % 360.0) + 360.0) % 360.0; changed() }
    }

    private fun pickOverlap() {
        val a = field("%", f("%.0f", frontPct)); val b = field("%", f("%.0f", sidePct))
        form("Superposición", listOf(label("Frontal (entre fotos de una línea)"), a, label("Lateral (entre líneas)"), b)) {
            frontPct = a.num(75.0).coerceIn(5.0, 95.0); sidePct = b.num(75.0).coerceIn(5.0, 95.0); changed() }
    }

    private fun pickSpeed() {
        val e = field("m/s", f("%.1f", speedOverride ?: plan?.stats?.cruiseSpeedMps ?: 7.0))
        form("Velocidad", listOf(label("«Auto» usa la máxima sin movimiento borroso ni fotos perdidas."), e),
            neutral = "Auto" to { speedOverride = null; changed() }) { speedOverride = e.num(7.0).coerceIn(1.0, 15.0); changed() }
    }

    private fun pickTime() {
        val e = field("minutos", f("%.0f", maxMinutes))
        form("Tiempo máximo por batería", listOf(label("Minutos de vuelo útiles antes del regreso. Define cuántas baterías necesitas."), e)) { maxMinutes = e.num(17.0).coerceIn(3.0, 60.0); changed() }
    }

    private fun pickOffset() {
        val e = field("m", f("%.0f", AppGraph.heightOffsetM), signed = true)
        form("Desplazamiento de altura", listOf(label("Se suma a toda la altura al exportar el KMZ (si despegas más alto o más bajo que el punto planificado)."), e)) {
            AppGraph.heightOffsetM = e.num(0.0).coerceIn(-100.0, 100.0); refreshTiles() }
    }

    private fun pickDem() = choose("Elevación del terreno", listOf("Sin DEM (altura plana)", "SRTM 30 m (descargar la zona)", "Mi GeoTIFF…"), if (useDem) 1 else 0) { i ->
        when (i) {
            0 -> { useDem = false; changed() }
            1 -> { useDem = true; downloadSrtm() }
            2 -> pick(REQ_DEM)
        }
    }

    private fun downloadSrtm() {
        val base = pts.ifEmpty { takeoff?.let { listOf(it) } ?: emptyList() }
        if (base.isEmpty()) { say("Dibuja el área primero para saber qué zona de elevación descargar."); return }
        val names = TilePlanner.srtmTileNames(TilePlanner.bbox(base, 200.0))
        say("Descargando elevación SRTM: ${names.joinToString()}…")
        thread {
            try {
                val got = SrtmDownloader(DemSetup.srtmDir(this)).ensure(names) { d, t -> AppGraph.ui { say("SRTM $d/$t") } }
                demCache = null
                AppGraph.ui { say(if (got.isEmpty()) "Sin datos SRTM para esta zona." else "Elevación lista (${got.joinToString()})"); changed() }
            } catch (e: Exception) { AppGraph.ui { say("Falló la descarga SRTM: ${e.message}. Necesita internet.") } }
        }
    }

    private fun searchDialog() {
        val e = field("lat, lng  (ej: -20.64, -65.20)", "", decimal = false)
        form("Ir a coordenadas", listOf(e)) {
            val n = e.text.toString().replace(',', ' ').trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
            if (n.size == 2 && n[0] in -90.0..90.0 && n[1] in -180.0..180.0) map.centerOn(LatLng(n[0], n[1]), 17.0) else say("Escribe latitud y longitud, por ejemplo: -20.64, -65.20")
        }
    }

    private fun droneDialog() {
        val m = spinner(DroneModel.values().map { "${it.displayName}  [${driverLabel(it.driver)}]" }).apply { setSelection(model.ordinal) }
        val c = spinner(model.cameras.map { it.displayName })
        m.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                c.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, DroneModel.values()[pos].cameras.map { it.displayName })
            }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        c.setSelection(cameraIdx.coerceIn(0, model.cameras.lastIndex))
        form("Dron y cámara", listOf(label("Dron"), m, label("Cámara"), c)) {
            model = DroneModel.values()[m.selectedItemPosition]; cameraIdx = c.selectedItemPosition.coerceAtLeast(0); customCamera = null; changed()
        }
    }

    private fun driverLabel(k: DriverKind) = when (k) { DriverKind.MSDK_V4 -> "SDK v4"; DriverKind.MSDK_V5 -> "SDK v5"; DriverKind.WPML_EXPORT -> "KMZ→Fly"; DriverKind.SIMULATOR -> "sim" }

    private fun editCameraDialog() {
        val c = camera()
        val w = field("Sensor ancho mm", c.sensorWidthMm.toString()); val h = field("Sensor alto mm", c.sensorHeightMm.toString())
        val fe = field("Focal equiv. 35 mm", f("%.1f", c.focalEquivalent35mm)); val px = field("Px ancho", c.imageWidthPx.toString(), false)
        val py = field("Px alto", c.imageHeightPx.toString(), false); val ti = field("Intervalo mín. s", c.minShotIntervalSec.toString())
        form("Cámara personalizada", listOf(w, h, fe, px, py, ti)) {
            try {
                customCamera = CameraProfile.fromEquivalent("custom", "Personalizada", w.num(c.sensorWidthMm), h.num(c.sensorHeightMm), fe.num(24.0),
                    px.num(c.imageWidthPx.toDouble()).toInt(), py.num(c.imageHeightPx.toDouble()).toInt(), ti.num(2.0)); changed()
            } catch (e: Exception) { say("Datos de cámara inválidos: ${e.message}") }
        }
    }

    private fun moreMenu() {
        val items = listOf(
            "Dron y cámara…", "Cámara personalizada…", "Perfil DJI Fly (KMZ)…",
            "Foto en cada waypoint: ${if (everyWp) "SÍ" else "no"}", "Modo simulación: ${if (simulate) "SÍ" else "no"}",
            "Mapa y elevación sin internet…", "Misiones guardadas…", "Usar mi ubicación como despegue", "Acceso directo en pantalla",
        )
        choose("Más opciones", items, -1) { i ->
            when (i) {
                0 -> droneDialog(); 1 -> editCameraDialog(); 2 -> pick(REQ_PROFILE)
                3 -> { everyWp = !everyWp; changed() }
                4 -> { simulate = !simulate; say(if (simulate) "Simulación activada: «Volar» usa un dron virtual." else "Simulación desactivada.") }
                5 -> offlineDialog(); 6 -> missionsDialog()
                7 -> { if (!MyLocation.hasPermission(this)) MyLocation.request(this, REQ_LOC) else MyLocation.last(this)?.let { takeoff = it; map.showMarker("takeoff", it, "Despegue"); changed() } ?: say("Sin posición del celular todavía.") }
                8 -> pinShortcut()
            }
        }
    }

    private fun offlineDialog() {
        val base = if (pts.isNotEmpty()) pts.toList() else { say("Dibuja un área primero."); return }
        val b = TilePlanner.bbox(base, 200.0)
        val zMin = 14; val zMax = 18
        val n = TilePlanner.count(b, zMin, zMax)
        val srtm = TilePlanner.srtmTileNames(b)
        AlertDialog.Builder(this).setTitle("Trabajo sin internet")
            .setMessage(f("Mapa base: %d teselas (z%d–z%d) ≈ %.0f MB.\nOjo: los mapas gratuitos (OpenStreetMap, Esri) no permiten descarga masiva; si falla, recorre la zona con internet y se guarda sola en el teléfono.\nElevación SRTM: %s (≈ 25 MB por tile) se descarga siempre.",
                n, zMin, zMax, TilePlanner.estimateMb(n), srtm.joinToString()))
            .setPositiveButton("Descargar") { _, _ ->
                map.downloadOffline(b, zMin, zMax, { d, t -> AppGraph.ui { say("Mapa: $d / $t") } }, { _, msg -> AppGraph.ui { say(msg) } })
                useDem = true; downloadSrtm()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun missionsDialog() {
        val list = AppGraph.store.list()
        if (list.isEmpty()) { say("No hay misiones guardadas."); return }
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", Locale.ROOT)
        AlertDialog.Builder(this).setTitle("Misiones guardadas")
            .setItems(list.map { "${it.name} · ${it.status} · ${fmt.format(java.util.Date(it.updatedMs))}" }.toTypedArray()) { _, i ->
                val s = list[i]
                val p = AppGraph.store.loadPlan(s.missionId) ?: run { say("Plan ilegible."); return@setItems }
                val ctl = AppGraph.createController(model, simulate, p, s.name).getOrElse { say(it.message ?: "Error"); return@setItems }
                if (!ctl.capabilities.autonomousExecution) { say("Reanudar solo aplica a modelos con SDK o simulación."); return@setItems }
                AppGraph.plan = p; AppGraph.controller = ctl; AppGraph.restoreMissionId = s.missionId
                startActivity(Intent(this, FlightActivity::class.java))
            }.setNegativeButton("Cerrar", null).show()
    }

    // ================================================================== exportar / volar
    private fun fly() {
        val p = plan ?: run { say("Marca primero el área para generar la ruta."); return }
        val name = "skyplan_" + java.text.SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(java.util.Date())
        val ctl = AppGraph.createController(model, simulate, p, name).getOrElse { say(it.message ?: "Error"); return }
        AppGraph.model = model; AppGraph.plan = p; AppGraph.controller = ctl; AppGraph.restoreMissionId = null
        if (ctl.capabilities.autonomousExecution) { startActivity(Intent(this, FlightActivity::class.java)); return }
        val profile = AppGraph.wpmlProfile(model)
        if (profile.verifiedAgainstFly) exportNow(ctl, name, p)
        else AlertDialog.Builder(this).setTitle("Perfil DJI sin verificar")
            .setMessage("Para ${model.displayName} se usará un perfil de aeronave NO verificado (M3E). DJI Fly puede rechazar el KMZ. Usa «Más → Perfil DJI Fly» con un KMZ exportado desde Fly para fijar los valores reales.")
            .setPositiveButton("Exportar igualmente") { _, _ -> exportNow(ctl, name, p) }.setNegativeButton("Cancelar", null).show()
    }

    private fun exportNow(ctl: IDroneController, name: String, p: FlightPlan) {
        val session = MissionSession("m${System.currentTimeMillis()}", name, p, ctl, AppGraph.store, { b -> Async.launch({ AppGraph.ui { say(it.message ?: "Error") } }) { b() } })
        Async.launch({ AppGraph.ui { say("Error al exportar: ${it.message}") } }) {
            val r = session.start()
            AppGraph.ui {
                say(when (r) {
                    StartResult.Exported -> "KMZ guardado en: " + (ctl as WpmlExportController).lastExport.joinToString { it.second }
                    is StartResult.Failed -> "Fallo: ${r.message}"
                    else -> r.toString()
                })
            }
        }
    }

    // ================================================================== archivos (SAF)
    private fun pick(req: Int) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), req)
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0 && c.moveToFirst()) c.getString(i) else null
        } ?: "archivo"

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val name = displayName(uri)
        try {
            when (requestCode) {
                REQ_GEO -> importGeo(name, contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                REQ_DEM -> { val file = contentResolver.openInputStream(uri)!!.use { DemSetup.importGeoTiff(this, name, it) }; demCache = null; useDem = true; say("DEM importado: ${file.name}"); changed() }
                REQ_PROFILE -> importProfile(name, contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            }
        } catch (e: Exception) { say("No se pudo importar: ${e.message}") }
    }

    private fun importGeo(name: String, bytes: ByteArray) {
        val feats = GeoImport.parse(name, bytes)
        feats.firstOrNull { it.kind == FeatureKind.POINT }?.let { takeoff = it.points[0]; map.showMarker("takeoff", takeoff, "Despegue") }
        val shape = feats.firstOrNull { it.kind == FeatureKind.POLYGON } ?: feats.firstOrNull { it.kind == FeatureKind.POLYLINE }
        if (shape == null) { say("El archivo solo tenía puntos (usado como despegue)."); changed(); return }
        pts.clear(); pts += shape.points
        if (shape.kind == FeatureKind.POLYLINE) patternIdx = 2 else if (patternIdx >= 2) patternIdx = 0
        redrawGeometry(); map.fitTo(pts); changed()
        val extras = feats.count { it.kind != FeatureKind.POINT } - 1
        say(buildString {
            append("Importado: ${shape.name} (${shape.points.size} vértices)")
            if (extras > 0) append(" · el archivo tiene $extras formas más; se usó la primera")
            if (shape.holeCount > 0) append(" · ${shape.holeCount} huecos ignorados")
        })
    }

    private fun importProfile(name: String, bytes: ByteArray) {
        val text = if (name.lowercase().endsWith(".kmz")) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                generateSequence { z.nextEntry }.firstOrNull { it.name.endsWith("waylines.wpml") || it.name.endsWith("template.kml") }?.let { String(z.readBytes()) }
            } ?: throw IllegalArgumentException("El KMZ no contiene waylines.wpml ni template.kml")
        } else String(bytes)
        val p = WpmlDroneProfile.fromWaylinesXml(text, model.displayName) ?: throw IllegalArgumentException("No se encontró droneEnumValue/payloadEnumValue")
        AppGraph.saveWpmlProfile(model, p)
        say("Perfil guardado para ${model.displayName}: aeronave ${p.droneEnumValue}/${p.droneSubEnumValue}, payload ${p.payloadEnumValue}")
    }

    // ================================================================== acceso directo en pantalla
    private fun launchIntent(simulate: Boolean) =
        Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).putExtra("simulate", simulate)

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); applyLaunchIntent(intent) }

    private fun applyLaunchIntent(i: Intent?) { if (i?.getBooleanExtra("simulate", false) == true) simulate = true }

    private fun registerShortcuts() {
        if (Build.VERSION.SDK_INT < 25) return
        val sm = getSystemService(ShortcutManager::class.java) ?: return
        val sim = ShortcutInfo.Builder(this, "simulate").setShortLabel("Simulación").setLongLabel("SkyPlan – modo simulación")
            .setIcon(Icon.createWithResource(this, applicationInfo.icon)).setIntent(launchIntent(true)).build()
        try { sm.dynamicShortcuts = listOf(sim) } catch (_: Exception) { }
    }

    private fun pinShortcut() {
        val sm = if (Build.VERSION.SDK_INT >= 26) getSystemService(ShortcutManager::class.java) else null
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            say("Abre el menú de aplicaciones, mantén pulsado el icono de SkyPlan y arrástralo a la pantalla de inicio."); return
        }
        val info = ShortcutInfo.Builder(this, "skyplan_home").setShortLabel("SkyPlan").setLongLabel("SkyPlan – planificar vuelo")
            .setIcon(Icon.createWithResource(this, applicationInfo.icon)).setIntent(launchIntent(false)).build()
        if (!sm.requestPinShortcut(info, null)) say("Tu lanzador no permitió crear el acceso directo; arrastra el icono desde el menú de apps.")
    }

    // ================================================================== ciclo de vida
    override fun onResume() { super.onResume(); map.onResume(); phone.start() }
    override fun onPause() { super.onPause(); map.onPause(); phone.stop() }

    private companion object { const val REQ_GEO = 1; const val REQ_DEM = 2; const val REQ_PROFILE = 3; const val REQ_LOC = 4 }
}
