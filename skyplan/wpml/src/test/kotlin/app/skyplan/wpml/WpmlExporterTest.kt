package app.skyplan.wpml

import app.skyplan.core.camera.CameraCatalog
import app.skyplan.core.model.*
import app.skyplan.core.planner.*
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.*

class WpmlExporterTest {
    private val proj = LocalProjection(LatLng(-20.64, -65.20))
    private val poly = listOf(Vec2(0.0, 0.0), Vec2(400.0, 0.0), Vec2(400.0, 300.0), Vec2(0.0, 300.0)).map(proj::toLatLng)
    private val params = SurveyParams(CameraCatalog.MAVIC_3, AltitudeSpec.Agl(100.0))
    private val opts = WpmlExportOptions(WpmlDroneProfile.MAVIC_3E_DOCUMENTED, "Prueba Camargo #1", clockMs = { 1_700_000_000_000L })

    @Test fun exportsValidKmzWithBothFiles() {
        val m = WpmlExporter.export(SurveyPlanner.planArea(poly, params), opts).single()
        WpmlExporter.validate(m)
        assertEquals("Prueba_Camargo_1.kmz", m.fileName)
        val names = ZipInputStream(ByteArrayInputStream(m.kmz)).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf("wpmz/template.kml", "wpmz/waylines.wpml"), names)
    }

    @Test fun waylinesContainsIntervalTriggerPerLine() {
        val plan = SurveyPlanner.planArea(poly, params)
        val m = WpmlExporter.export(plan, opts).single()
        val lines = plan.stats.lineCount
        assertEquals(lines, Regex("multipleDistance").findAll(m.waylinesWpml).count())
        assertTrue(m.waylinesWpml.contains("<wpml:actionTriggerParam>${"%.1f".format(java.util.Locale.ROOT, plan.stats.shotSpacingM)}</wpml:actionTriggerParam>"))
        assertTrue(m.waylinesWpml.contains("<wpml:droneEnumValue>77</wpml:droneEnumValue>"))
        assertTrue(m.waylinesWpml.contains("<wpml:executeHeightMode>relativeToStartPoint</wpml:executeHeightMode>"))
        // un único gimbalRotate (el pitch no cambia)
        assertEquals(1, Regex("gimbalRotate</wpml:actionActuatorFunc>").findAll(m.waylinesWpml).count())
        // formato decimal con punto y orden lon,lat
        assertTrue(Regex("<coordinates>-65\\.\\d{8},-20\\.\\d{8}</coordinates>").containsMatchIn(m.waylinesWpml))
        assertEquals(plan.waypoints.size, Regex("<wpml:index>").findAll(m.waylinesWpml).count())
    }

    @Test fun splitsByWaypointLimitAtLineBoundaries() {
        val plan = SurveyPlanner.planArea(poly, params.copy(shotMode = ShotMode.AT_EVERY_WAYPOINT))
        val ms = WpmlExporter.export(plan, opts.copy(maxWaypointsPerMission = 60))
        assertTrue(ms.size > 1)
        assertEquals(plan.waypoints.size, ms.sumOf { it.waypointCount })
        ms.forEach { assertTrue(it.waypointCount <= 60); WpmlExporter.validate(it) }
        assertTrue(ms.first().fileName.contains("_part1of${ms.size}"))
        // cada parte reindexa desde 0
        ms.forEach { assertTrue(it.waylinesWpml.contains("<wpml:index>0</wpml:index>")) }
    }

    @Test fun atEveryWaypointUsesReachPointPhotos() {
        val plan = SurveyPlanner.planArea(poly, params.copy(shotMode = ShotMode.AT_EVERY_WAYPOINT))
        val m = WpmlExporter.export(plan, opts.copy(maxWaypointsPerMission = 10_000)).single()
        assertEquals(0, Regex("multipleDistance").findAll(m.waylinesWpml).count())
        assertEquals(plan.shots.size, Regex("takePhoto</wpml:actionActuatorFunc>").findAll(m.waylinesWpml).count())
    }

    @Test fun orbitUsesExplicitHeadingAndGimbal() {
        val plan = SurveyPlanner.planOrbit(LatLng(-20.64, -65.20), 30.0, params.copy(altitude = AltitudeSpec.Agl(50.0)))
        val m = WpmlExporter.export(plan, opts).single()
        WpmlExporter.validate(m)
        assertTrue(m.waylinesWpml.contains("smoothTransition"))
        assertTrue(m.waylinesWpml.contains("<wpml:waypointHeadingAngleEnable>1</wpml:waypointHeadingAngleEnable>"))
    }

    @Test fun heightOffsetApplies() {
        val plan = SurveyPlanner.planArea(poly, params)
        val m = WpmlExporter.export(plan, opts.copy(heightOffsetM = 7.5)).single()
        assertTrue(m.waylinesWpml.contains("<wpml:executeHeight>107.500</wpml:executeHeight>"))
    }

    @Test fun droneProfileParsedFromFlyExport() {
        val xml = "<wpml:droneInfo><wpml:droneEnumValue>99</wpml:droneEnumValue><wpml:droneSubEnumValue>1</wpml:droneSubEnumValue></wpml:droneInfo>" +
            "<wpml:payloadInfo><wpml:payloadEnumValue>89</wpml:payloadEnumValue><wpml:payloadPositionIndex>0</wpml:payloadPositionIndex></wpml:payloadInfo>"
        val p = WpmlDroneProfile.fromWaylinesXml(xml, "demo")!!
        assertEquals(99, p.droneEnumValue); assertEquals(1, p.droneSubEnumValue); assertEquals(89, p.payloadEnumValue)
        assertTrue(p.verifiedAgainstFly)
        assertNull(WpmlDroneProfile.fromWaylinesXml("<x/>", "n"))
    }
}

class WpmlExportControllerTest {
    private val proj = LocalProjection(LatLng(-20.64, -65.20))
    private val poly = listOf(Vec2(0.0, 0.0), Vec2(300.0, 0.0), Vec2(300.0, 200.0), Vec2(0.0, 200.0)).map(proj::toLatLng)
    private val plan = SurveyPlanner.planArea(poly, SurveyParams(CameraCatalog.MAVIC_3, AltitudeSpec.Agl(100.0)))

    @Test fun sessionEndsInExportedStateAndSavesKmz() {
        val saved = ArrayList<String>()
        val ctl = WpmlExportController(WpmlExportOptions(WpmlDroneProfile.MAVIC_3E_DOCUMENTED, "lote")) { m -> saved += m.fileName; "Descargas/SkyPlan/${m.fileName}" }
        val session = app.skyplan.core.drone.MissionSession("x", "lote", plan, ctl, app.skyplan.core.drone.InMemoryMissionStore(), { app.skyplan.core.drone.SyncRunner.run(it) })
        val r = app.skyplan.core.drone.SyncRunner.run { session.start() }
        assertEquals(app.skyplan.core.drone.StartResult.Exported, r)
        assertEquals(app.skyplan.core.drone.MissionState.EXPORTED, session.state)
        assertEquals(listOf("lote.kmz"), saved)
        assertEquals("Descargas/SkyPlan/lote.kmz", ctl.lastExport.single().second)
        assertTrue(app.skyplan.core.drone.SyncRunner.run { ctl.start() }.isFailure)
    }
}
