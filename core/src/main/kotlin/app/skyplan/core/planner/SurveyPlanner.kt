package app.skyplan.core.planner

import app.skyplan.core.model.*
import kotlin.math.*

/**
 * Motor geométrico: polígono / corredor / órbita + perfil de cámara => waypoints ordenados
 * y puntos de disparo. Puro Kotlin (sin Android) => 100 % testeable en JVM.
 */
object SurveyPlanner {

    // ------------------------------------------------------------------ Área (cuadrícula 2D / doble 3D)
    fun planArea(polygon: List<LatLng>, params: SurveyParams): FlightPlan {
        val ring = PolygonUtils.normalizeRing(polygon)
        require(ring.size >= 3) { "El polígono necesita al menos 3 vértices distintos" }
        val proj = LocalProjection(LatLng(ring.map { it.lat }.average(), ring.map { it.lng }.average()))
        val poly = ring.map(proj::toEnu)
        require(abs(PolygonUtils.signedArea(poly)) > 1.0) { "Área degenerada (< 1 m²)" }
        require(!PolygonUtils.selfIntersects(poly)) { "El polígono se autointerseca" }

        val d = derive(params)
        val ext = params.lineExtensionM ?: d.shotSpacing
        val theta1 = params.flightHeadingDeg?.let { ((it % 360.0) + 360.0) % 360.0 } ?: optimalHeadingDeg(poly)
        val headings = when (params.pattern) {
            PatternType.GRID_2D -> listOf(theta1)
            PatternType.GRID_3D -> listOf(theta1, (theta1 + 90.0) % 360.0)
        }
        var cursor: Vec2? = params.takeoff?.let(proj::toEnu)
        val paths = ArrayList<List<Vec2>>()
        for (h in headings) {
            val ordered = orderSegments(scanSegments(poly, h, d.lineSpacing, ext), cursor)
            ordered.forEach { paths += listOf(it.first, it.second) }
            cursor = ordered.lastOrNull()?.second ?: cursor
        }
        require(paths.isNotEmpty()) { "No se generaron líneas de vuelo (¿polígono demasiado pequeño?)" }
        return assemble(PlanKind.AREA, paths, proj, params, d, theta1)
    }

    // ------------------------------------------------------------------ Corredor lineal
    fun planCorridor(centerline: List<LatLng>, widthM: Double, params: SurveyParams): FlightPlan {
        require(widthM > 1.0) { "Ancho de corredor > 1 m" }
        val pts0 = PolygonUtils.normalizeRing(centerline)
        require(pts0.size >= 2) { "El eje necesita al menos 2 vértices" }
        val proj = LocalProjection(LatLng(pts0.map { it.lat }.average(), pts0.map { it.lng }.average()))
        val pts = ArrayList<Vec2>()
        for (p in pts0.map(proj::toEnu)) if (pts.isEmpty() || pts.last().dist(p) > 0.5) pts += p
        require(pts.size >= 2) { "Eje degenerado" }

        val d = derive(params)
        val ext = params.lineExtensionM ?: d.shotSpacing
        val usable = widthM - d.lineSpacing
        val n = if (usable <= 0) 1 else ceil(usable / d.lineSpacing - 1e-9).toInt() + 1
        val offsets = (0 until n).map { if (n == 1) 0.0 else -usable / 2 + it * usable / (n - 1) }
        val base = offsets.map { extendEnds(offsetPolyline(pts, it), ext) }
        val from = params.takeoff?.let(proj::toEnu) ?: pts.first()

        var best: List<List<Vec2>>? = null
        var bestCost = Double.MAX_VALUE
        for (reverseOrder in listOf(false, true)) for (startForward in listOf(true, false)) {
            val seq = if (reverseOrder) base.reversed() else base
            val oriented = seq.mapIndexed { i, l -> if ((i % 2 == 0) == startForward) l else l.reversed() }
            var cost = from.dist(oriented.first().first())
            for (i in 0 until oriented.size - 1) cost += oriented[i].last().dist(oriented[i + 1].first())
            if (cost < bestCost) { bestCost = cost; best = oriented }
        }
        return assemble(PlanKind.CORRIDOR, best!!, proj, params, d, null)
    }

    private fun extendEnds(path: List<Vec2>, ext: Double): List<Vec2> {
        if (ext <= 0) return path
        val a = path[0]; val a1 = path[1]
        val z = path[path.size - 1]; val z1 = path[path.size - 2]
        val da = (a - a1); val dz = (z - z1)
        val out = ArrayList(path)
        out[0] = a + da * (ext / da.norm())
        out[out.size - 1] = z + dz * (ext / dz.norm())
        return out
    }

    // ------------------------------------------------------------------ Orbital
    /**
     * Órbita alrededor de [center] a radio [radiusM]; la cámara apunta al sujeto (a [subjectHeightM]
     * sobre el suelo). Un waypoint por foto, con rumbo hacia el centro.
     */
    fun planOrbit(
        center: LatLng, radiusM: Double, params: SurveyParams,
        subjectHeightM: Double = 0.0, startBearingDeg: Double = 0.0,
        clockwise: Boolean = true, maxAngularStepDeg: Double = 10.0,
    ): FlightPlan {
        require(radiusM >= 5.0) { "Radio mínimo 5 m" }
        require(maxAngularStepDeg in 1.0..45.0) { "maxAngularStepDeg en 1..45" }
        val d = derive(params)
        require(d.agl - subjectHeightM > 1.0) { "La altura de vuelo debe superar la del sujeto en > 1 m" }
        val proj = LocalProjection(center)
        val elev = params.elevation
        val gCenter = elev?.elevationM(center)
        val takeoffElev = params.takeoff?.let { elev?.elevationM(it) } ?: gCenter ?: 0.0
        val height = if (elev != null) (gCenter ?: takeoffElev) + d.agl - takeoffElev else d.agl
        val dv = d.agl - subjectHeightM
        val slant = hypot(radiusM, dv)
        val pitch = params.gimbalPitchDeg ?: -Math.toDegrees(atan2(dv, radiusM))
        val stepDeg = min(maxAngularStepDeg, Math.toDegrees(d.shotSpacing / radiusM))
        val n = ceil(360.0 / stepDeg).toInt().coerceAtLeast(8)
        val dir = if (clockwise) 1.0 else -1.0
        val speed = min(d.speed, 5.0)
        val arc = 2 * PI * radiusM / n
        val wps = (0 until n).map { i ->
            val b = ((startBearingDeg + dir * i * 360.0 / n) % 360.0 + 360.0) % 360.0
            val br = Math.toRadians(b)
            Waypoint(
                index = i, position = proj.toLatLng(Vec2(radiusM * sin(br), radiusM * cos(br))),
                role = WaypointRole.ORBIT, lineIndex = 0, distAlongLineM = i * arc,
                groundElevationM = gCenter, aglM = d.agl, heightAboveTakeoffM = height,
                speedMps = speed, headingDeg = (b + 180.0) % 360.0, gimbalPitchDeg = pitch,
                takePhoto = true, photoIntervalToNextM = null,
            )
        }
        val shots = wps.map { ShotPoint(it.index, it.position, it.heightAboveTakeoffM, 0, it.distAlongLineM, it.headingDeg) }
        val warnings = ArrayList(d.warnings)
        if (n > 99) warnings += "La órbita tiene $n waypoints; el exportador la dividirá si excede el límite de DJI Fly."
        val meta = PlanMeta(params.turnPenaltyS, params.transitSpeedMps ?: min(params.camera.maxCruiseSpeedMps, 10.0), params.batteryUsableMin)
        val base = MissionStats(
            gsdCm = d.gsdM * (slant / d.agl) * 100, aglM = d.agl,
            footprintAcrossM = d.footprint.acrossM, footprintAlongM = d.footprint.alongM,
            lineSpacingM = 0.0, shotSpacingM = arc, cruiseSpeedMps = speed, speedLimitedBy = d.limit,
            lineCount = 1, waypointCount = n, photoCount = n, surveyDistanceM = 0.0,
            totalDistanceM = 0.0, durationS = 0.0, batteriesNeeded = null,
        )
        return FlightPlan(
            PlanKind.ORBIT, params.camera, ShotMode.AT_EVERY_WAYPOINT, wps, shots,
            recomputeStats(base, wps, shots, params.takeoff, meta), meta, params.takeoff,
            if (elev != null) takeoffElev else null, null, warnings,
        )
    }

    // ------------------------------------------------------------------ Ensamblado común
    private data class Station(val dist: Double, val mandatory: Boolean)

    private fun assemble(
        kind: PlanKind, paths: List<List<Vec2>>, proj: LocalProjection,
        p: SurveyParams, d: Derived, heading: Double?,
    ): FlightPlan {
        val elev = p.elevation
        val atEvery = p.shotMode == ShotMode.AT_EVERY_WAYPOINT
        val warnings = ArrayList(d.warnings)
        val takeoffGround: Double? = p.takeoff?.let { elev?.elevationM(it) }
            ?: elev?.elevationM(proj.toLatLng(paths.first().first()))
        val takeoffElev = takeoffGround ?: 0.0
        var missing = 0

        val wps = ArrayList<Waypoint>()
        val shots = ArrayList<ShotPoint>()
        var lineIdx = 0
        for (path in paths) {
            val cum = cumulative(path)
            val total = cum.last()
            if (total < 0.5) continue

            // Estaciones: vértices (obligatorias) + muestreo regular (terreno o 1 por foto).
            val step = if (atEvery) d.shotSpacing else if (elev != null) p.terrainSampleStepM else null
            val raw = ArrayList<Station>()
            cum.forEach { raw += Station(it, true) }
            if (step != null) { var s = step; while (s < total - 0.05) { raw += Station(s, atEvery); s += step } }
            raw.sortBy { it.dist }
            val st = ArrayList<Station>()
            for (r in raw) {
                if (st.isNotEmpty() && r.dist - st.last().dist < 0.05) {
                    if (r.mandatory && !st.last().mandatory) st[st.lastIndex] = r
                } else st += r
            }
            val dists = DoubleArray(st.size) { st[it].dist }
            val pos = st.map { pointAt(path, cum, it.dist) }
            val z: DoubleArray? = elev?.let { e ->
                var last = takeoffElev
                DoubleArray(st.size) { i ->
                    val v = e.elevationM(proj.toLatLng(pos[i]))
                    if (v == null) { missing++; last } else { last = v; v }
                }
            }
            val keep = when {
                atEvery -> BooleanArray(st.size) { true }
                z != null -> simplifyProfile(dists, z, BooleanArray(st.size) { st[it].mandatory }, p.terrainToleranceM)
                else -> BooleanArray(st.size) { st[it].mandatory }
            }
            val kept = st.indices.filter { keep[it] }
            val heights = DoubleArray(kept.size) { k -> z?.let { it[kept[k]] + d.agl - takeoffElev } ?: d.agl }
            val keptDist = DoubleArray(kept.size) { dists[kept[it]] }

            for ((k, i) in kept.withIndex()) {
                wps += Waypoint(
                    index = wps.size, position = proj.toLatLng(pos[i]),
                    role = when (k) { 0 -> WaypointRole.LINE_START; kept.lastIndex -> WaypointRole.LINE_END; else -> WaypointRole.LINE_MID },
                    lineIndex = lineIdx, distAlongLineM = dists[i],
                    groundElevationM = z?.get(i), aglM = d.agl, heightAboveTakeoffM = heights[k],
                    speedMps = d.speed, headingDeg = headingAt(path, cum, dists[i]), gimbalPitchDeg = d.pitch,
                    takePhoto = atEvery,
                    photoIntervalToNextM = if (!atEvery && k < kept.lastIndex) d.shotSpacing else null,
                )
            }
            // Puntos de disparo (== waypoints en modo AT_EVERY_WAYPOINT)
            val shotDists: List<Double> = if (atEvery) kept.map { dists[it] }
            else (0..floor(total / d.shotSpacing + 1e-9).toInt()).map { it * d.shotSpacing }
            for (s in shotDists) {
                shots += ShotPoint(
                    index = shots.size, position = proj.toLatLng(pointAt(path, cum, s)),
                    heightAboveTakeoffM = interp(keptDist, heights, s), lineIndex = lineIdx,
                    distAlongLineM = s, headingDeg = headingAt(path, cum, s),
                )
            }
            lineIdx++
        }
        if (missing > 0) warnings += "$missing muestras sin dato de elevación (DEM incompleto): se usó el último valor válido."
        if (wps.size > 99) warnings += "${wps.size} waypoints: el exportador WPML dividirá la misión por límite de DJI Fly."

        val meta = PlanMeta(p.turnPenaltyS, p.transitSpeedMps ?: min(p.camera.maxCruiseSpeedMps, 10.0), p.batteryUsableMin)
        val base = MissionStats(
            gsdCm = d.gsdM * 100, aglM = d.agl,
            footprintAcrossM = d.footprint.acrossM, footprintAlongM = d.footprint.alongM,
            lineSpacingM = d.lineSpacing, shotSpacingM = d.shotSpacing, cruiseSpeedMps = d.speed, speedLimitedBy = d.limit,
            lineCount = 0, waypointCount = 0, photoCount = 0, surveyDistanceM = 0.0,
            totalDistanceM = 0.0, durationS = 0.0, batteriesNeeded = null,
        )
        return FlightPlan(
            kind, p.camera, p.shotMode, wps, shots, recomputeStats(base, wps, shots, p.takeoff, meta), meta,
            p.takeoff, takeoffGround, heading, warnings,
        )
    }
}
