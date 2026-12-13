package app.skyplan.core

import app.skyplan.core.camera.CameraCatalog
import app.skyplan.core.camera.Photogrammetry
import app.skyplan.core.model.*
import app.skyplan.core.planner.*
import app.skyplan.core.terrain.ElevationProvider
import app.skyplan.core.terrain.SrtmHgtProvider
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.test.*

class PlannerTest {
    private val origin = LatLng(-20.6400, -65.2000)           // zona de Camargo, Chuquisaca
    private val proj = LocalProjection(origin)
    private fun rect(w: Double, h: Double, at: Vec2 = Vec2(0.0, 0.0)) = listOf(
        Vec2(0.0, 0.0), Vec2(w, 0.0), Vec2(w, h), Vec2(0.0, h)).map { proj.toLatLng(it + at) }

    private val params = SurveyParams(
        camera = CameraCatalog.MAVIC_3, altitude = AltitudeSpec.Agl(100.0),
        frontOverlap = 0.80, sideOverlap = 0.70,
    )

    @Test fun gsdMatchesPublishedFigures() {
        // Mavic 3 @ 100 m ≈ 2.7 cm/px
        assertEquals(2.67, Photogrammetry.gsdM(CameraCatalog.MAVIC_3, 100.0) * 100, 0.05)
        // ida y vuelta GSD <-> AGL
        val agl = Photogrammetry.aglForGsd(CameraCatalog.AIR_2S, 0.03)
        assertEquals(0.03, Photogrammetry.gsdM(CameraCatalog.AIR_2S, agl), 1e-9)
        // equivalente 35 mm coherente con la ficha
        assertEquals(24.0, CameraCatalog.MINI_4_PRO_48MP.focalEquivalent35mm, 0.01)
    }

    @Test fun projectionRoundTripAndScale() {
        val p = LatLng(-20.65, -65.19)
        val back = proj.toLatLng(proj.toEnu(p))
        assertEquals(p.lat, back.lat, 1e-9); assertEquals(p.lng, back.lng, 1e-9)
        // 0.001° de latitud ≈ 110.6 km/° => ~110.6 m
        assertEquals(110.6, proj.toEnu(LatLng(-20.639, -65.2)).y, 0.5)
    }

    @Test fun rectangleGivesExpectedLinesShotsAndSpacing() {
        val plan = SurveyPlanner.planArea(rect(200.0, 100.0), params)
        val st = plan.stats
        assertEquals(140.8, st.footprintAcrossM, 0.5)
        assertEquals(42.2, st.lineSpacingM, 0.2)
        assertEquals(21.1, st.shotSpacingM, 0.1)
        assertEquals(3, st.lineCount)                                     // (100-42.2)/42.2 -> 2 -> +1
        assertEquals(6, plan.waypoints.size)                              // 2 por línea, terreno plano
        // rumbo óptimo = paralelo al lado largo (E-W => 90°)
        assertEquals(90.0, plan.flightHeadingDeg!!, 0.5)
        // espaciado real entre líneas <= calculado (solape >= pedido)
        val ps = plan.waypoints.filter { it.role == WaypointRole.LINE_START }.map { proj.toEnu(it.position) }
        for (i in 0 until ps.size - 1) assertTrue(abs(ps[i + 1].y - ps[i].y) <= st.lineSpacingM + 1e-6)
        // fotos: consecutivas a shotSpacing dentro de cada línea
        val l0 = plan.shots.filter { it.lineIndex == 0 }
        assertEquals(12, l0.size)
        val e = l0.map { proj.toEnu(it.position) }
        for (i in 0 until e.size - 1) assertEquals(st.shotSpacingM, e[i].dist(e[i + 1]), 1e-3)
        // la cobertura alcanza los bordes del polígono
        assertTrue(plan.waypoints.minOf { proj.toEnu(it.position).x } < 0.0)
        assertTrue(plan.waypoints.maxOf { proj.toEnu(it.position).x } > 200.0)
    }

    @Test fun serpentineAlternatesDirection() {
        val plan = SurveyPlanner.planArea(rect(200.0, 100.0), params)
        val h = (0 until 3).map { li -> plan.waypoints.first { it.lineIndex == li }.headingDeg }
        assertEquals(abs(h[0] - h[1]), 180.0, 0.5)
        assertEquals(abs(h[1] - h[2]), 180.0, 0.5)
        // consecutivas: fin de línea k y comienzo de k+1 están a ~ un espaciado
        val enu = plan.waypoints.map { proj.toEnu(it.position) }
        val endL0 = enu[1]; val startL1 = enu[2]
        assertTrue(endL0.dist(startL1) < plan.stats.lineSpacingM + 1.0)
    }

    @Test fun takeoffPicksNearestExtremeLine() {
        val tk = proj.toLatLng(Vec2(-10.0, 105.0))   // cerca de la línea norte
        val plan = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(takeoff = tk))
        val first = proj.toEnu(plan.waypoints.first().position)
        assertTrue(first.y > 50.0, "debe empezar por la línea norte, y=${first.y}")
        assertTrue(first.x < 100.0, "y por el extremo oeste")
    }

    @Test fun doubleGridAddsPerpendicularPassAndOblique() {
        val p2 = SurveyPlanner.planArea(rect(200.0, 100.0), params)
        val p3 = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(pattern = PatternType.GRID_3D))
        assertTrue(p3.stats.lineCount > p2.stats.lineCount)
        assertEquals(-75.0, p3.waypoints.first().gimbalPitchDeg, 1e-9)
        assertEquals(-90.0, p2.waypoints.first().gimbalPitchDeg, 1e-9)
        // las líneas de la 2.ª pasada son perpendiculares a las de la 1.ª (módulo 180°)
        val firstPass = p2.stats.lineCount
        val hA = p3.waypoints.first { it.lineIndex == 0 }.headingDeg
        val hB = p3.waypoints.first { it.lineIndex == firstPass }.headingDeg
        val diff = ((hB - hA) % 180.0 + 180.0) % 180.0
        assertEquals(90.0, diff, 0.5)
        // la 2.ª pasada empieza cerca de donde acabó la 1.ª (sin cruzar el polígono)
        val endFirst = proj.toEnu(p3.waypoints.last { it.lineIndex == firstPass - 1 }.position)
        val startSecond = proj.toEnu(p3.waypoints.first { it.lineIndex == firstPass }.position)
        assertTrue(endFirst.dist(startSecond) < 150.0, "transición ${endFirst.dist(startSecond)} m")
    }

    @Test fun concavePolygonKeepsLinesInsideAndMayHaveSeveralSegments() {
        // "U" invertida: dos brazos separados por una muesca
        val u = listOf(Vec2(0.0, 0.0), Vec2(200.0, 0.0), Vec2(200.0, 120.0), Vec2(130.0, 120.0), Vec2(130.0, 50.0),
            Vec2(70.0, 50.0), Vec2(70.0, 120.0), Vec2(0.0, 120.0)).map(proj::toLatLng)
        val plan = SurveyPlanner.planArea(u, params.copy(flightHeadingDeg = 90.0, lineExtensionM = 0.0))
        assertTrue(plan.stats.lineCount >= 4)
        // ningún waypoint dentro de la muesca (x 70..130, y 50..120)
        for (w in plan.waypoints) {
            val e = proj.toEnu(w.position)
            assertFalse(e.x > 70.5 && e.x < 129.5 && e.y > 50.5, "waypoint en la muesca: $e")
        }
    }

    @Test fun invalidPolygonsRejected() {
        val bow = listOf(Vec2(0.0, 0.0), Vec2(100.0, 100.0), Vec2(100.0, 0.0), Vec2(0.0, 100.0)).map(proj::toLatLng)
        assertFailsWith<IllegalArgumentException> { SurveyPlanner.planArea(bow, params) }
        assertFailsWith<IllegalArgumentException> { SurveyPlanner.planArea(rect(100.0, 100.0).take(2), params) }
    }

    @Test fun terrainFollowingKeepsConstantAgl() {
        // Plano inclinado + una colina gaussiana; MSNM base 2400 m
        val dem = ElevationProvider { p ->
            val e = proj.toEnu(p)
            2400.0 + 0.10 * e.x + 25.0 * exp(-((e.x - 100).pow(2) + (e.y - 50).pow(2)) / (2 * 30.0.pow(2)))
        }
        val tk = proj.toLatLng(Vec2(-5.0, -5.0))
        val plan = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(elevation = dem, takeoff = tk, terrainToleranceM = 1.0))
        val tkElev = plan.takeoffGroundElevationM!!
        assertEquals(dem.elevationM(tk)!!, tkElev, 1e-9)
        assertTrue(plan.waypoints.size > 6, "debe haber waypoints intermedios por terreno")
        for (w in plan.waypoints) {
            assertEquals(100.0, w.heightAboveTakeoffM - (w.groundElevationM!! - tkElev), 1e-6)
        }
        // fidelidad del perfil: la altura interpolada entre waypoints se desvía <= tolerancia del terreno real
        val line = plan.waypoints.filter { it.lineIndex == 0 }
        for (s in plan.shots.filter { it.lineIndex == 0 }) {
            val g = dem.elevationM(s.position)!!
            val agl = s.heightAboveTakeoffM + tkElev - g
            assertTrue(abs(agl - 100.0) <= 1.0 + 0.8, "AGL en foto ${s.index} = $agl")   // tol + curvatura de muestreo
        }
        assertTrue(line.first().role == WaypointRole.LINE_START && line.last().role == WaypointRole.LINE_END)
    }

    @Test fun speedLimitsAndOverrideWarning() {
        val p = SurveyPlanner.planArea(rect(200.0, 100.0), params)
        // Mavic 3: blur = 0.0267*0.5*800 = 10.7 m/s; intervalo = 0.9*21.1/0.7 = 27 -> límite blur
        assertEquals(SpeedLimit.MOTION_BLUR, p.stats.speedLimitedBy)
        assertEquals(10.7, p.stats.cruiseSpeedMps, 0.2)
        val fast = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(speedOverrideMps = 14.0))
        assertTrue(fast.warnings.any { "riesgo" in it })
        assertEquals(SpeedLimit.USER_OVERRIDE, fast.stats.speedLimitedBy)
        // Mini 4 Pro 48 MP: limitado por ciclo de la cámara
        val mini = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(camera = CameraCatalog.MINI_4_PRO_48MP))
        assertEquals(SpeedLimit.MIN_SHOT_INTERVAL, mini.stats.speedLimitedBy)
    }

    @Test fun gsdAltitudeSpecAndLegalWarning() {
        val p = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(altitude = AltitudeSpec.Gsd.cm(2.0)))
        assertEquals(2.0, p.stats.gsdCm, 1e-6)
        assertEquals(75.0, p.stats.aglM, 1.0)
        val hi = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(altitude = AltitudeSpec.Agl(150.0)))
        assertTrue(hi.warnings.any { "DGAC" in it })
    }

    @Test fun atEveryWaypointModeMakesOneWaypointPerShot() {
        val p = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(shotMode = ShotMode.AT_EVERY_WAYPOINT))
        assertEquals(p.shots.size, p.waypoints.size)
        assertTrue(p.waypoints.all { it.takePhoto && it.photoIntervalToNextM == null })
    }

    @Test fun resumeStartsExactlyAtNextShot() {
        val tk = proj.toLatLng(Vec2(-5.0, -5.0))
        val plan = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(takeoff = tk, batteryUsableMin = 10.0))
        val last = 17                                   // línea 1, a mitad
        val r = plan.resumeAfterShot(last)!!
        assertEquals(last + 1, r.shots.first().index)
        assertEquals(plan.shots[last + 1].position, r.waypoints.first().position)
        assertEquals(plan.shots.size - (last + 1), r.shots.size)
        assertTrue(r.stats.totalDistanceM < plan.stats.totalDistanceM)
        assertEquals(0, r.waypoints.first().index)
        assertNull(plan.resumeAfterShot(plan.shots.last().index))
        // resumir desde el principio de la última línea no duplica ni pierde fotos
        val lastLineFirst = plan.shots.first { it.lineIndex == 2 }.index
        val r2 = plan.resumeAfterShot(lastLineFirst - 1)!!
        assertEquals(plan.shots.size - lastLineFirst, r2.shots.size)
        assertEquals(1, r2.stats.lineCount)
    }

    @Test fun corridorBuildsParallelLines() {
        val axis = listOf(Vec2(0.0, 0.0), Vec2(300.0, 0.0), Vec2(300.0, 200.0)).map(proj::toLatLng)
        val plan = SurveyPlanner.planCorridor(axis, 120.0, params)
        assertTrue(plan.stats.lineCount >= 2)
        // cada línea tiene un waypoint en el quiebre (3 waypoints)
        val line0 = plan.waypoints.filter { it.lineIndex == 0 }
        assertEquals(3, line0.size)
        assertEquals(PlanKind.CORRIDOR, plan.kind)
    }

    @Test fun orbitFacesSubject() {
        val plan = SurveyPlanner.planOrbit(origin, 40.0, params.copy(altitude = AltitudeSpec.Agl(60.0)), subjectHeightM = 20.0)
        assertTrue(plan.waypoints.size >= 36)
        val w = plan.waypoints[0]
        assertEquals(-Math.toDegrees(atan2(40.0, 40.0)), w.gimbalPitchDeg, 1e-6)  // 60-20 = 40 de caída sobre 40 m
        for (wp in plan.waypoints) {
            val e = proj.toEnu(wp.position)
            assertEquals(40.0, e.norm(), 0.05)
            assertEquals(azimuthDeg(e, Vec2(0.0, 0.0)), wp.headingDeg, 0.1)
        }
    }

    @Test fun srtmReaderBilinear() {
        val dir = File(System.getProperty("java.io.tmpdir"), "srtm_test_${System.nanoTime()}").apply { mkdirs() }
        val n = 1201
        val bb = ByteBuffer.allocate(n * n * 2)
        for (r in 0 until n) for (c in 0 until n) bb.putShort((2000 + r + 2 * c).toShort())  // r crece al sur
        File(dir, "S21W066.hgt").writeBytes(bb.array())
        SrtmHgtProvider(dir).use { srtm ->
            // esquina NW del tile: lat=-20.0 (borde norte), lng=-66.0 => fila 0, col 0
            assertEquals(2000.0, srtm.elevationM(LatLng(-20.0001, -65.9999))!!, 0.5)
            // punto intermedio: lat -20.5 => fila 600; lng -65.5 => col 600 -> 2000+600+1200
            assertEquals(3800.0, srtm.elevationM(LatLng(-20.5, -65.5))!!, 1e-6)
            assertNull(srtm.elevationM(LatLng(-10.5, -65.5)))   // tile inexistente
        }
        dir.deleteRecursively()
    }

    @Test fun areaAndLengthHelpers() {
        val sq = rect(100.0, 200.0)
        assertEquals(20000.0, PolygonUtils.areaM2(sq), 5.0)
        assertEquals(0.0, PolygonUtils.areaM2(sq.take(2)))
        val line = listOf(Vec2(0.0, 0.0), Vec2(300.0, 0.0), Vec2(300.0, 400.0)).map(proj::toLatLng)
        assertEquals(700.0, PolygonUtils.lengthM(line), 1.0)
    }

    @Test fun cameraAngleValidationAndWarnings() {
        assertFailsWith<IllegalArgumentException> { params.copy(gimbalPitchDeg = 70.0) }
        assertFailsWith<IllegalArgumentException> { params.copy(gimbalPitchDeg = -95.0) }
        val nadir = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(gimbalPitchDeg = -90.0))
        assertTrue(nadir.warnings.none { "Cámara" in it })
        val oblique = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(gimbalPitchDeg = -45.0))
        assertTrue(oblique.warnings.any { "oblicua" in it })
        assertTrue(SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(pattern = PatternType.GRID_3D)).warnings.none { "oblicua" in it })
        assertEquals(-45.0, oblique.waypoints.first().gimbalPitchDeg, 1e-9)
        val horizontal = SurveyPlanner.planArea(rect(200.0, 100.0), params.copy(gimbalPitchDeg = 0.0))
        assertTrue(horizontal.warnings.any { "horizontal" in it })
        val up = SurveyPlanner.planOrbit(origin, 40.0, params.copy(altitude = AltitudeSpec.Agl(60.0), gimbalPitchDeg = 30.0))
        assertEquals(30.0, up.waypoints.first().gimbalPitchDeg, 1e-9)
    }
}
