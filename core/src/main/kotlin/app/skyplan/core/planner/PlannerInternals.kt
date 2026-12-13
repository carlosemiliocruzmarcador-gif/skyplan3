package app.skyplan.core.planner

import app.skyplan.core.camera.Footprint
import app.skyplan.core.camera.Photogrammetry
import app.skyplan.core.model.*
import kotlin.math.*

internal class Derived(
    val agl: Double,
    val gsdM: Double,
    val footprint: Footprint,
    val lineSpacing: Double,
    val shotSpacing: Double,
    val speed: Double,
    val limit: SpeedLimit,
    val pitch: Double,
    val warnings: List<String>,
)

internal fun derive(p: SurveyParams): Derived {
    val cam = p.camera
    val agl = when (val a = p.altitude) {
        is AltitudeSpec.Agl -> a.meters
        is AltitudeSpec.Gsd -> Photogrammetry.aglForGsd(cam, a.metersPerPx)
    }
    require(agl > 1.0) { "La altura AGL debe ser > 1 m (calculada: $agl)" }
    val gsd = Photogrammetry.gsdM(cam, agl)
    val fp = Photogrammetry.footprint(cam, agl)
    val lineSpacing = fp.acrossM * (1.0 - p.sideOverlap)
    val shotSpacing = fp.alongM * (1.0 - p.frontOverlap)
    val warnings = ArrayList<String>()

    val blurV = Photogrammetry.maxSpeedNoBlurMps(gsd, p.shutterSpeedSec, p.maxBlurPx)
    val intervalV = 0.9 * shotSpacing / cam.minShotIntervalSec   // 10 % de margen sobre el ciclo de la cámara
    val maxV = cam.maxCruiseSpeedMps
    var v = minOf(blurV, intervalV, maxV)
    var limit = when (v) {
        blurV -> SpeedLimit.MOTION_BLUR
        intervalV -> SpeedLimit.MIN_SHOT_INTERVAL
        else -> SpeedLimit.AIRCRAFT_MAX
    }
    p.speedOverrideMps?.let { o ->
        require(o > 0.5) { "speedOverrideMps debe ser > 0.5" }
        if (o > v) warnings += "Velocidad forzada (%.1f m/s) supera el límite seguro (%.1f m/s, %s): riesgo de blur o fotos perdidas."
            .format(java.util.Locale.ROOT, o, v, limit)
        v = o; limit = SpeedLimit.USER_OVERRIDE
    }
    if (agl > p.legalMaxAglM) warnings += "AGL %.0f m supera el máximo configurado (%.0f m). Verifica la normativa local (DGAC)."
        .format(java.util.Locale.ROOT, agl, p.legalMaxAglM)
    val pitch = p.gimbalPitchDeg ?: if (p.pattern == PatternType.GRID_3D) -75.0 else -90.0
    if (p.gimbalPitchDeg != null && pitch > -80.0) {   // solo si el usuario eligió el ángulo (el -75° por defecto del 3D no avisa)
        val centerGsdCm = if (pitch >= -5.0) null else gsd * 100.0 / Math.cos(Math.toRadians(90.0 + pitch))
        warnings += if (pitch >= -10.0)
            "Cámara casi horizontal (${"%.0f".format(java.util.Locale.ROOT, pitch)}°): útil para fachadas o estructuras (corredor/órbita), no para mapear terreno. El GSD del plano es solo nominal."
        else
            "Cámara oblicua (${"%.0f".format(java.util.Locale.ROOT, pitch)}°): el GSD en el centro de la imagen es ≈ ${"%.1f".format(java.util.Locale.ROOT, centerGsdCm)} cm/px y los espaciados se calculan como si fuera vertical (conservador)."
    }
    return Derived(agl, gsd, fp, lineSpacing, shotSpacing, v, limit, pitch, warnings)
}

// ---------- Geometría de barrido ----------

internal data class Seg(val a: Vec2, val b: Vec2, val scan: Int)

/** Rumbo (0..180) de línea que minimiza la extensión transversal => menos líneas y menos giros. */
internal fun optimalHeadingDeg(poly: List<Vec2>): Double {
    var best = 0.0
    var bestExt = Double.MAX_VALUE
    for (i in poly.indices) {
        val a = poly[i]; val b = poly[(i + 1) % poly.size]
        if (a.dist(b) < 1e-6) continue
        val th = azimuthDeg(a, b)
        val r = Vec2(cos(Math.toRadians(th)), -sin(Math.toRadians(th)))
        val proj = poly.map { it dot r }
        val ext = proj.max() - proj.min()
        if (ext < bestExt - 1e-6) { bestExt = ext; best = th }
    }
    return best % 180.0
}

/**
 * Barrido por scanlines con regla de intervalo semiabierto (robusto ante vértices exactos y
 * polígonos cóncavos). Las líneas se reparten uniformemente entre vmin+s/2 y vmax-s/2, de modo que
 * el espaciado real nunca excede el calculado (solape >= solicitado) y el borde queda cubierto.
 */
internal fun scanSegments(poly: List<Vec2>, headingDeg: Double, spacing: Double, extension: Double): List<Seg> {
    val th = Math.toRadians(headingDeg)
    val d = Vec2(sin(th), cos(th))      // dirección de vuelo
    val r = Vec2(cos(th), -sin(th))     // a la derecha de la dirección de vuelo
    val u = poly.map { it dot d }
    val v = poly.map { it dot r }
    val vmin = v.min(); val vmax = v.max()
    val inset = spacing / 2.0
    val usable = (vmax - vmin) - 2 * inset
    val n = if (usable <= 0) 1 else ceil(usable / spacing - 1e-9).toInt() + 1
    val out = ArrayList<Seg>()
    for (k in 0 until n) {
        val vk = if (n == 1) (vmin + vmax) / 2 else vmin + inset + k * usable / (n - 1)
        val xs = ArrayList<Double>()
        for (i in poly.indices) {
            val j = (i + 1) % poly.size
            val v1 = v[i]; val v2 = v[j]
            if ((v1 <= vk && vk < v2) || (v2 <= vk && vk < v1)) {
                xs += u[i] + (vk - v1) * (u[j] - u[i]) / (v2 - v1)
            }
        }
        xs.sort()
        var i = 0
        while (i + 1 < xs.size) {
            val ua = xs[i] - extension; val ub = xs[i + 1] + extension
            if (ub - ua > 0.5) out += Seg(d * ua + r * vk, d * ub + r * vk, k)
            i += 2
        }
    }
    return out
}

/**
 * Ordena y orienta los segmentos: empieza en una línea extrema (primera/última) cerca de [from] y
 * encadena por vecino más próximo. En polígonos convexos produce el serpentín clásico.
 */
internal fun orderSegments(segs: List<Seg>, from: Vec2?): List<Pair<Vec2, Vec2>> {
    if (segs.isEmpty()) return emptyList()
    val minScan = segs.minOf { it.scan }
    val maxScan = segs.maxOf { it.scan }
    val remaining = segs.toMutableList()
    val out = ArrayList<Pair<Vec2, Vec2>>()
    var cur = from ?: segs.first { it.scan == minScan }.a
    var first = true
    while (remaining.isNotEmpty()) {
        val cands = if (first) remaining.filter { it.scan == minScan || it.scan == maxScan } else remaining
        var best: Seg? = null
        var flip = false
        var bestD = Double.MAX_VALUE
        for (s in cands) {
            val da = cur.dist(s.a); val db = cur.dist(s.b)
            if (da < bestD) { best = s; flip = false; bestD = da }
            if (db < bestD) { best = s; flip = true; bestD = db }
        }
        val s = best!!
        remaining.remove(s)
        val (p, q) = if (flip) s.b to s.a else s.a to s.b
        out += p to q
        cur = q
        first = false
    }
    return out
}

/** Desplaza una polilínea [off] metros a la izquierda (+) o derecha (-) con mitra limitada. */
internal fun offsetPolyline(pts: List<Vec2>, off: Double): List<Vec2> {
    val n = pts.size
    val segN = (0 until n - 1).map { i ->
        val d = pts[i + 1] - pts[i]; val l = d.norm()
        Vec2(-d.y / l, d.x / l)
    }
    return pts.indices.map { i ->
        if (i == 0) pts[0] + segN[0] * off
        else if (i == n - 1) pts[i] + segN[n - 2] * off
        else {
            val s = segN[i - 1] + segN[i]
            val sl = s.norm()
            val nrm = if (sl < 1e-9) segN[i] else s * (1.0 / sl)
            val cosHalf = (nrm dot segN[i]).coerceAtLeast(0.34)  // límite de mitra ~3x
            pts[i] + nrm * (off / cosHalf)
        }
    }
}

// ---------- Perfil de terreno ----------

/** Douglas-Peucker sobre el perfil (distancia, elevación); conserva los puntos obligatorios. */
internal fun simplifyProfile(d: DoubleArray, z: DoubleArray, mandatory: BooleanArray, tol: Double): BooleanArray {
    val n = d.size
    val keep = BooleanArray(n) { mandatory[it] || it == 0 || it == n - 1 }
    fun run(lo0: Int, hi0: Int) {
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(lo0, hi0))
        while (stack.isNotEmpty()) {
            val (lo, hi) = stack.removeLast()
            if (hi - lo < 2) continue
            var worst = -1.0; var idx = -1
            for (i in lo + 1 until hi) {
                val t = (d[i] - d[lo]) / (d[hi] - d[lo])
                val e = abs(z[i] - (z[lo] + t * (z[hi] - z[lo])))
                if (e > worst) { worst = e; idx = i }
            }
            if (worst > tol) {
                keep[idx] = true
                stack.addLast(intArrayOf(lo, idx)); stack.addLast(intArrayOf(idx, hi))
            }
        }
    }
    var start = 0
    for (i in 1 until n) if (keep[i]) { run(start, i); start = i }
    return keep
}

internal fun pointAt(path: List<Vec2>, cum: DoubleArray, s: Double): Vec2 {
    val ss = s.coerceIn(0.0, cum.last())
    var i = 0
    while (i < cum.size - 2 && ss > cum[i + 1]) i++
    val l = cum[i + 1] - cum[i]
    val t = if (l < 1e-9) 0.0 else (ss - cum[i]) / l
    return path[i] + (path[i + 1] - path[i]) * t
}

internal fun headingAt(path: List<Vec2>, cum: DoubleArray, s: Double): Double {
    val ss = s.coerceIn(0.0, cum.last())
    var i = 0
    while (i < cum.size - 2 && ss >= cum[i + 1]) i++
    return azimuthDeg(path[i], path[i + 1])
}

internal fun cumulative(path: List<Vec2>): DoubleArray {
    val c = DoubleArray(path.size)
    for (i in 1 until path.size) c[i] = c[i - 1] + path[i].dist(path[i - 1])
    return c
}

internal fun interp(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
    if (x <= xs.first()) return ys.first()
    if (x >= xs.last()) return ys.last()
    var i = 0
    while (i < xs.size - 2 && x > xs[i + 1]) i++
    val l = xs[i + 1] - xs[i]
    return if (l < 1e-9) ys[i] else ys[i] + (x - xs[i]) / l * (ys[i + 1] - ys[i])
}

// ---------- Estadísticas dinámicas ----------

internal fun recomputeStats(
    base: MissionStats, wps: List<Waypoint>, shots: List<ShotPoint>, takeoff: LatLng?, meta: PlanMeta,
): MissionStats {
    if (wps.isEmpty()) return base.copy(lineCount = 0, waypointCount = 0, photoCount = 0,
        surveyDistanceM = 0.0, totalDistanceM = 0.0, durationS = 0.0, batteriesNeeded = null)
    val proj = LocalProjection(wps.first().position)
    val enu = wps.map { proj.toEnu(it.position) }
    var survey = 0.0; var transit = 0.0; var time = 0.0
    for (i in 0 until wps.size - 1) {
        val a = wps[i]; val b = wps[i + 1]
        val dist = hypot(enu[i].dist(enu[i + 1]), b.heightAboveTakeoffM - a.heightAboveTakeoffM)
        if (a.lineIndex == b.lineIndex) { survey += dist; time += dist / a.speedMps }
        else { transit += dist; time += dist / meta.transitSpeedMps }
    }
    val lines = wps.map { it.lineIndex }.distinct().size
    time += lines * meta.turnPenaltyS
    if (takeoff != null) {
        val t = proj.toEnu(takeoff)
        val up = hypot(t.dist(enu.first()), wps.first().heightAboveTakeoffM)
        val down = hypot(t.dist(enu.last()), wps.last().heightAboveTakeoffM)
        transit += up + down; time += (up + down) / meta.transitSpeedMps
    }
    val batteries = meta.batteryUsableMin?.let { ceil(time / (it * 60.0)).toInt().coerceAtLeast(1) }
    return base.copy(
        lineCount = lines, waypointCount = wps.size, photoCount = shots.size,
        surveyDistanceM = survey, totalDistanceM = survey + transit, durationS = time, batteriesNeeded = batteries,
    )
}
