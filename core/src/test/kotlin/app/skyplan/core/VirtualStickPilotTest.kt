package app.skyplan.core

import app.skyplan.core.camera.CameraCatalog
import app.skyplan.core.drone.*
import app.skyplan.core.model.*
import app.skyplan.core.planner.*
import java.util.Random
import kotlin.math.*
import kotlin.test.*

/** Dron simulado: respuesta de velocidad con retardo, giro y ascenso limitados, viento y telemetría atrasada. */
private class SimDrone(val proj: LocalProjection, start: Vec2, var h: Double, var yaw: Double, val swapAxes: Boolean = false, seed: Long = 7) {
    var pos = start; var vel = Vec2(0.0, 0.0); var tMs = 0L
    private val rng = Random(seed)
    private val history = ArrayDeque<Triple<Long, Vec2, Pair<Double, Double>>>()   // para telemetría con 0.2 s de retardo
    var wind = Vec2(0.0, 0.0)
    fun apply(cmd: StickCommand, dt: Double) {
        val c = if (swapAxes) Vec2(cmd.northMps, cmd.eastMps) else Vec2(cmd.eastMps, cmd.northMps)   // ejes cruzados (para probar AxisProbe)
        vel += (c - vel) * (1 - exp(-dt / 0.5))
        val gust = Vec2((rng.nextDouble() - 0.5) * 0.4, (rng.nextDouble() - 0.5) * 0.4)
        pos += (vel + wind * 0.4 + gust) * dt      // el controlador de vuelo rechaza la mayor parte del viento; queda un 40 %
        val dy = ((cmd.yawDeg - yaw + 540) % 360) - 180
        yaw = (yaw + dy.coerceIn(-60 * dt, 60 * dt) + 360) % 360
        h += (cmd.targetHeightM - h).coerceIn(-3 * dt, 3 * dt)
        tMs += (dt * 1000).toLong()
        history.addLast(Triple(tMs, pos, h to yaw)); while (history.size > 3) history.removeFirst()
    }
    fun telemetry(): PilotInput { val (t, p, hy) = history.firstOrNull() ?: Triple(tMs, pos, h to yaw); return PilotInput(t, proj.toLatLng(p), hy.first, hy.second) }
}

class VirtualStickPilotTest {
    private val origin = LatLng(-20.64, -65.20)
    private val projG = LocalProjection(origin)
    private fun rect(w: Double, h: Double) = listOf(Vec2(0.0, 0.0), Vec2(w, 0.0), Vec2(w, h), Vec2(0.0, h)).map(projG::toLatLng)
    private val params = SurveyParams(CameraCatalog.AIR_2S, AltitudeSpec.Agl(60.0), frontOverlap = 0.75, sideOverlap = 0.7, takeoff = origin)
    private val plan = SurveyPlanner.planArea(rect(160.0, 90.0), params)

    private class Run(val captured: List<Pair<Int, Vec2>>, val times: List<Long>, val maxCross: Double, val maxSpeed: Double, val done: Boolean, val seconds: Double, val pilot: VirtualStickPilot, val log: List<StickCommand>)

    private fun fly(p: FlightPlan, wind: Vec2 = Vec2(0.0, 0.0), onTick: (Int, VirtualStickPilot, SimDrone) -> Unit = { _, _, _ -> }): Run {
        val proj = LocalProjection(p.waypoints.first().position)
        val drone = SimDrone(proj, projOf(p, origin), 5.0, 0.0).also { it.wind = wind }
        val pilot = VirtualStickPilot(p)
        val captured = ArrayList<Pair<Int, Vec2>>(); val times = ArrayList<Long>(); val log = ArrayList<StickCommand>()
        var maxSpeed = 0.0; var maxCross = 0.0; var i = 0
        val enu = p.waypoints.map { proj.toEnu(it.position) }
        while (i < 36000 && !pilot.finished) {
            val cmd = pilot.step(drone.telemetry())
            log += cmd
            cmd.shotToTrigger?.let { idx -> captured += idx to (drone.pos + drone.vel * 0.35); times += drone.tMs }   // la foto se toma 0.35 s después
            if (cmd.phase == PilotPhase.LINE && pilot.targetIndex > 0) {
                val a = enu[pilot.targetIndex - 1]; val b = enu[pilot.targetIndex]; val d = (b - a) * (1.0 / (b - a).norm())
                val rel = drone.pos - a; val s = rel dot d
                if (s in 5.0..((b - a).norm() - 5.0)) maxCross = max(maxCross, (rel - d * s).norm())
            }
            drone.apply(cmd, 0.1); maxSpeed = max(maxSpeed, drone.vel.norm()); i++
            onTick(i, pilot, drone)
        }
        return Run(captured, times, maxCross, maxSpeed, pilot.finished, i / 10.0, pilot, log)
    }
    private fun projOf(p: FlightPlan, ll: LatLng) = LocalProjection(p.waypoints.first().position).toEnu(ll)

    @Test fun completesPlanAndFiresEveryShotOnce() {
        val r = fly(plan)
        assertTrue(r.done, "no terminó en ${r.seconds} s")
        assertEquals(plan.shots.map { it.index }, r.captured.map { it.first }.sorted(), "fotos faltantes/duplicadas")
        assertEquals(r.captured.size, r.captured.map { it.first }.toSet().size)
    }

    @Test fun photosLandNearPlannedPositionsAndTrackIsStraight() {
        val r = fly(plan)
        val proj = LocalProjection(plan.waypoints.first().position)
        val worst = r.captured.maxOf { (idx, p) -> p.dist(proj.toEnu(plan.shots.first { it.index == idx }.position)) }
        assertTrue(worst < 3.5, "foto a $worst m de su posición planificada")
        assertTrue(r.maxCross < 2.5, "error lateral máximo ${r.maxCross} m")
        assertTrue(r.maxSpeed <= plan.stats.cruiseSpeedMps.coerceAtLeast(8.0) * 1.2, "velocidad máx ${r.maxSpeed}")
    }

    @Test fun respectsCameraMinIntervalAndNoPhotosInTransit() {
        val r = fly(plan)
        val minMs = (CameraCatalog.AIR_2S.minShotIntervalSec * 1000).toLong()
        r.times.zipWithNext().forEach { (a, b) -> assertTrue(b - a >= minMs, "fotos separadas ${b - a} ms < $minMs") }
        // ninguna orden de foto mientras la fase es tránsito
        assertTrue(r.log.filter { it.shotToTrigger != null }.none { it.phase == PilotPhase.TRANSIT || it.phase == PilotPhase.CLIMB })
    }

    @Test fun alignsBeforeEachLineAndHoldsOnPause() {
        val firstShotOfLine = plan.shots.groupBy { it.lineIndex }.mapValues { it.value.first().index }
        val headingByLine = plan.waypoints.groupBy { it.lineIndex }.mapValues { it.value.first().headingDeg }
        var travel = 0.0; var anchor: Vec2? = null; var rest: Vec2? = null; var drift = 0.0
        val r = fly(plan) { i, pilot, drone ->
            if (i == 600) { pilot.pause(); anchor = drone.pos }
            if (i in 601..800) travel = max(travel, drone.pos.dist(anchor!!))
            if (i == 700) rest = drone.pos                      // 10 s después de pausar ya debe estar detenido
            if (i in 701..800) drift = max(drift, drone.pos.dist(rest!!))
            if (i == 800) pilot.resume()
        }
        assertTrue(r.done)
        assertTrue(travel < 14.0, "frenó en $travel m")
        assertTrue(drift < 1.0, "derivó $drift m estando en pausa")
        // en cada primera foto de línea el rumbo ya estaba alineado (<15°)
        for ((line, idx) in firstShotOfLine) {
            val k = r.log.indexOfFirst { it.shotToTrigger == idx }
            assertTrue(k >= 0)
            val want = headingByLine[line]!!
            val got = r.log[k].yawDeg
            assertTrue(abs(((got - want + 540) % 360) - 180) < 10.0, "línea $line: yaw ordenado $got vs $want")
        }
    }

    @Test fun survivesSteadyWind() {
        val r = fly(plan, wind = Vec2(1.5, -1.0))
        assertTrue(r.done)
        assertEquals(plan.shots.size, r.captured.map { it.first }.toSet().size)
        assertTrue(r.maxCross < 4.0, "con viento el error lateral fue ${r.maxCross} m")
    }

    @Test fun terrainPlanFollowsHeightProfile() {
        val dem = app.skyplan.core.terrain.ElevationProvider { p -> 2400.0 + 0.12 * projG.toEnu(p).x }
        val tp = SurveyPlanner.planArea(rect(160.0, 90.0), params.copy(elevation = dem))
        val r = fly(tp)
        assertTrue(r.done)
        assertTrue(r.log.maxOf { it.targetHeightM } > r.log.filter { it.phase == PilotPhase.LINE }.minOf { it.targetHeightM } + 5.0)
        assertEquals(tp.shots.size, r.captured.map { it.first }.toSet().size)
    }

    @Test fun resumedPlanFlowsFromNextShot() {
        val resumed = plan.resumeAfterShot(20)!!
        val r = fly(resumed)
        assertTrue(r.done)
        assertEquals(resumed.shots.map { it.index }, r.captured.map { it.first }.sorted())
        assertEquals(21, r.captured.minOf { it.first })
    }

    @Test fun atEveryWaypointAndOrbitPhotosWork() {
        val ev = SurveyPlanner.planArea(rect(120.0, 60.0), params.copy(shotMode = ShotMode.AT_EVERY_WAYPOINT, altitude = AltitudeSpec.Agl(40.0)))
        val r1 = fly(ev); assertTrue(r1.done); assertEquals(ev.shots.size, r1.captured.map { it.first }.toSet().size)
        val orbit = SurveyPlanner.planOrbit(origin, 30.0, params.copy(altitude = AltitudeSpec.Agl(40.0)))
        val r2 = fly(orbit); assertTrue(r2.done); assertEquals(orbit.shots.size, r2.captured.map { it.first }.toSet().size)
    }

    @Test fun axisProbeDetectsNormalSwappedAndBroken() {
        assertEquals(AxisProbe.Result.Ok(AxisProbe.Mapping.NORMAL), AxisProbe.evaluate(Vec2(0.2, 2.5)))
        assertEquals(AxisProbe.Result.Ok(AxisProbe.Mapping.SWAPPED), AxisProbe.evaluate(Vec2(2.5, -0.3)))
        assertTrue(AxisProbe.evaluate(Vec2(0.1, 0.2)) is AxisProbe.Result.Abort)         // sin movimiento
        assertTrue(AxisProbe.evaluate(Vec2(0.0, -2.5)) is AxisProbe.Result.Abort)        // hacia el sur: eje invertido
        assertTrue(AxisProbe.evaluate(Vec2(-2.5, 0.0)) is AxisProbe.Result.Abort)        // hacia el oeste
        // con un dron simulado de ejes cruzados la prueba lo detecta de verdad
        val proj = LocalProjection(origin)
        val d = SimDrone(proj, Vec2(0.0, 0.0), 10.0, 0.0, swapAxes = true)
        repeat(30) { d.apply(StickCommand(1.5, 0.0, 10.0, 0.0, -90.0, null, PilotPhase.TRANSIT, 0, false), 0.1) }
        assertEquals(AxisProbe.Result.Ok(AxisProbe.Mapping.SWAPPED), AxisProbe.evaluate(d.pos))
    }
}
