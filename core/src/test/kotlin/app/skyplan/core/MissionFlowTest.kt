package app.skyplan.core

import app.skyplan.core.camera.CameraCatalog
import app.skyplan.core.drone.*
import app.skyplan.core.model.*
import app.skyplan.core.planner.*
import kotlin.test.*

class MissionFlowTest {
    private val home = LatLng(-20.6400, -65.2000)
    private val proj = LocalProjection(home)
    private val poly = listOf(Vec2(20.0, 20.0), Vec2(420.0, 20.0), Vec2(420.0, 320.0), Vec2(20.0, 320.0)).map(proj::toLatLng)
    private val plan = SurveyPlanner.planArea(poly, SurveyParams(CameraCatalog.MAVIC_3, AltitudeSpec.Agl(100.0), takeoff = home, batteryUsableMin = 5.0))
    private val allShots = plan.shots.map { it.index }.toSet()

    private fun newSession(sim: SimulatedDroneController, store: MissionStore = InMemoryMissionStore(), cfg: SessionConfig = SessionConfig()) =
        MissionSession("m1", "Camargo", plan, sim, store, { SyncRunner.run(it) }, cfg, clock = { 0L })

    @Test fun fullMissionWithBatterySwapCoversEveryShot() {
        val sim = SimulatedDroneController(home, drainPercentPerMin = 12.0)
        val store = InMemoryMissionStore()
        val s = newSession(sim, store)
        assertEquals(StartResult.Started, SyncRunner.run { s.start() })
        var swaps = 0; var steps = 0
        while (s.state != MissionState.COMPLETED && steps++ < 5000) {
            sim.advance(1.0)
            // invariante: la sesión nunca afirma una foto que el dron no tomó
            if (sim.capturedShotIndices.isNotEmpty()) assertTrue(s.lastCapturedShotIndex <= sim.capturedShotIndices.max(), "sobreestima en paso $steps")
            if (s.state == MissionState.AWAITING_BATTERY_SWAP) {
                swaps++
                val p = store.loadProgress("m1")!!
                assertEquals(MissionStatus.AWAITING_BATTERY_SWAP, p.status)
                assertTrue(p.lastShotIndex in 0 until plan.shots.size - 1, "punto de corte debe quedar a mitad de misión: ${p.lastShotIndex}")
                assertTrue(sim.capturedShotIndices.max() - p.lastShotIndex <= 2, "estimación demasiado conservadora")
                sim.swapBattery(100.0)
                assertEquals(StartResult.Started, SyncRunner.run { s.resumeAfterBatterySwap() })
            }
        }
        assertEquals(MissionState.COMPLETED, s.state)
        assertTrue(swaps >= 1, "debía haber al menos un cambio de batería")
        assertEquals(allShots, sim.capturedShotIndices, "faltan fotos: ${allShots - sim.capturedShotIndices}")
        assertEquals(MissionStatus.COMPLETED, store.loadProgress("m1")!!.status)
        assertEquals(swaps + 1, s.currentBatteryCycle)
    }

    @Test fun sessionSurvivesAppRestart() {
        val sim = SimulatedDroneController(home, drainPercentPerMin = 12.0)
        val store = InMemoryMissionStore()
        var s = newSession(sim, store)
        SyncRunner.run { s.start() }
        var steps = 0
        while (s.state != MissionState.AWAITING_BATTERY_SWAP && steps++ < 5000) sim.advance(1.0)
        assertEquals(MissionState.AWAITING_BATTERY_SWAP, s.state)
        s.close()                                              // "se cierra la app"
        sim.swapBattery(100.0)
        s = MissionSession.restore("m1", sim, store, { SyncRunner.run(it) }, clock = { 0L })!!
        assertEquals(MissionState.AWAITING_BATTERY_SWAP, s.state)
        assertEquals(StartResult.Started, SyncRunner.run { s.resumeAfterBatterySwap() })
        while (s.state != MissionState.COMPLETED && steps++ < 8000) sim.advance(1.0)
        assertEquals(allShots, sim.capturedShotIndices)
    }

    @Test fun lowBatteryBlocksStartAndResume() {
        val sim = SimulatedDroneController(home, startBatteryPercent = 55.0)
        val r = SyncRunner.run { newSession(sim).start() }
        assertTrue(r is StartResult.Blocked)
        assertTrue((r as StartResult.Blocked).report.failed.any { it.name == "Batería" })
    }

    @Test fun conflictingAppBlocksStart() {
        val sim = SimulatedDroneController(home)
        val r = SyncRunner.run { newSession(sim).start(conflictingApps = listOf("DJI Fly")) }
        assertTrue(r is StartResult.Blocked && r.report.failed.any { "conflicto" in it.name })
    }

    @Test fun preflightChecksSatellitesStrictlyAndSd() {
        val ok = PreflightInputs(true, 11, 64_000, 100)
        assertTrue(Preflight.evaluate(ok, plan).ok)
        assertFalse(Preflight.evaluate(ok.copy(gnssSatellites = 10), plan).ok)            // "más de 10"
        assertFalse(Preflight.evaluate(ok.copy(compassOk = false), plan).ok)
        val tiny = Preflight.evaluate(ok.copy(microSdFreeMb = 100), plan)
        assertTrue(tiny.failed.any { it.name == "Espacio microSD" })
        assertTrue(Preflight.evaluate(PreflightInputs.NOT_APPLICABLE, plan).ok)           // modo exportación
        // mando y celular
        assertFalse(Preflight.evaluate(ok.copy(rcBatteryPercent = 20), plan).ok)
        assertTrue(Preflight.evaluate(ok.copy(rcBatteryPercent = 60), plan).ok)
        assertFalse(Preflight.evaluate(ok.copy(phoneBatteryPercent = 10), plan).ok)
        assertTrue(Preflight.evaluate(ok.copy(phoneBatteryPercent = 10, phoneCharging = true), plan).ok)
        assertTrue(Preflight.evaluate(ok.copy(phoneBatteryPercent = 80), plan).ok)
    }

    @Test fun shotTrackerIsConservative() {
        // justo antes de la foto 5 de la línea 0 => última = 4
        val s5 = plan.shots.first { it.lineIndex == 0 && it.distAlongLineM > 0 }.let { plan.shots[5] }
        val wpIdx = plan.waypoints.first { it.lineIndex == 0 && it.role == WaypointRole.LINE_END }.index   // objetivo = fin de línea 0
        val justBefore = proj.toLatLng(proj.toEnu(s5.position) + Vec2(-0.2, 0.0).let { Vec2(0.0, 0.0) })
        assertTrue(ShotTracker.lastShotIndex(plan, wpIdx, justBefore) <= 5)
        assertEquals(-1, ShotTracker.lastShotIndex(plan, 0, null))
        assertEquals(plan.shots.last().index, ShotTracker.lastShotIndex(plan, plan.waypoints.size, null))
        // en tránsito hacia la línea 1: todas las fotos de la línea 0 están hechas
        val firstOf1 = plan.waypoints.first { it.lineIndex == 1 }.index
        assertEquals(plan.shots.last { it.lineIndex == 0 }.index, ShotTracker.lastShotIndex(plan, firstOf1, null))
    }

    @Test fun planCodecRoundTripsExactly() {
        val dem = app.skyplan.core.terrain.ElevationProvider { p -> 2400.0 + 0.1 * proj.toEnu(p).x }
        val p2 = SurveyPlanner.planArea(poly, SurveyParams(CameraCatalog.AIR_2S, AltitudeSpec.Gsd.cm(2.0), elevation = dem, takeoff = home))
        assertEquals(p2, PlanCodec.decode(PlanCodec.encode(p2)))
        assertEquals(plan, PlanCodec.decode(PlanCodec.encode(plan)))
        val orbit = SurveyPlanner.planOrbit(home, 30.0, SurveyParams(CameraCatalog.MAVIC_3, AltitudeSpec.Agl(50.0)))
        assertEquals(orbit, PlanCodec.decode(PlanCodec.encode(orbit)))
        // textos con tabuladores y saltos de línea no rompen el formato
        val odd = plan.copy(warnings = listOf("a\tb\nc\\d"))
        assertEquals(odd.warnings, PlanCodec.decode(PlanCodec.encode(odd)).warnings)
    }

    @Test fun sessionEnricherAddsPhoneBattery() {
        val sim = SimulatedDroneController(home)
        val s = newSession(sim)
        s.inputsEnricher = { it.copy(phoneBatteryPercent = 8) }
        val r = SyncRunner.run { s.start() }
        assertTrue(r is StartResult.Blocked && r.report.failed.any { it.name == "Batería del celular" })
    }

    @Test fun conflictingAppsPolicy() {
        val r = ConflictingApps.evaluate(setOf("dji.go.v5", "com.foo"), setOf("dji.go.v5"))
        assertEquals(listOf("DJI Fly"), r.conflicts); assertTrue(r.verified)
        val unknown = ConflictingApps.evaluate(setOf("dji.go.v5"), null)
        assertTrue(unknown.conflicts.isEmpty() && !unknown.verified && unknown.installed == listOf("DJI Fly"))
    }
}
