package app.skyplan.core.drone

import app.skyplan.core.camera.DriverKind
import app.skyplan.core.model.LatLng
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.model.Vec2
import app.skyplan.core.planner.FlightPlan
import java.io.Closeable
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dron virtual: vuela el plan, dispara fotos por distancia, gasta batería, hace RTH y permite cambiar batería.
 * Sirve para (a) probar toda la lógica de misión en JVM y (b) un "modo simulación" en la app sin dron.
 * Avanza solo cuando se llama a [advance] (tiempo determinista).
 */
class SimulatedDroneController(
    private val home: LatLng,
    startBatteryPercent: Double = 100.0,
    private val drainPercentPerMin: Double = 3.0,
    private val satellites: Int = 16,
    private val sdFreeMb: Long = 64_000,
    private val transitSpeedMps: Double = 10.0,
) : IDroneController {

    override val capabilities = DroneCapabilities(DriverKind.SIMULATOR, liveTelemetry = true, autonomousExecution = true, liveVideo = false)
    override var missionState: MissionState = MissionState.IDLE
        private set

    private val proj = LocalProjection(home)
    private val telemetryListeners = ArrayList<TelemetryListener>()
    private val eventListeners = ArrayList<MissionEventListener>()

    private var plan: FlightPlan? = null
    private var battery = startBatteryPercent
    private var pos = Vec2(0.0, 0.0)
    private var alt = 0.0
    private var heading = 0.0
    private var target = 0
    private var flying = false
    private var autoHome = false
    private var simMs = 0L
    private val captured = LinkedHashSet<Int>()

    /** Todas las fotos (índices globales) capturadas desde que existe el simulador. */
    val capturedShotIndices: Set<Int> get() = captured
    val batteryPercent: Double get() = battery
    val isFlying: Boolean get() = flying

    // ---- IDroneController
    override fun addTelemetryListener(l: TelemetryListener): Closeable { telemetryListeners += l; return Closeable { telemetryListeners -= l } }
    override fun addEventListener(l: MissionEventListener): Closeable { eventListeners += l; return Closeable { eventListeners -= l } }
    override suspend fun connect(): Result<Unit> = Result.success(Unit)
    override suspend fun readPreflightInputs() = PreflightInputs(true, satellites, sdFreeMb, battery.toInt(), true, rcBatteryPercent = 82)

    override suspend fun upload(plan: FlightPlan): Result<Unit> {
        if (flying) return Result.failure(IllegalStateException("No se puede subir una misión en vuelo"))
        this.plan = plan; target = 0; setState(MissionState.READY); return Result.success(Unit)
    }

    override suspend fun start(): Result<Unit> {
        if (plan == null) return Result.failure(IllegalStateException("Sin misión cargada"))
        flying = true; autoHome = false; setState(MissionState.RUNNING); return Result.success(Unit)
    }

    override suspend fun pause(): Result<Unit> { setState(MissionState.PAUSED); return Result.success(Unit) }
    override suspend fun resume(): Result<Unit> { setState(MissionState.RUNNING); return Result.success(Unit) }
    override suspend fun stop(): Result<Unit> { setState(MissionState.IDLE); return Result.success(Unit) }
    override suspend fun returnToHome(): Result<Unit> { setState(MissionState.RETURNING_HOME); return Result.success(Unit) }
    override suspend fun disconnect() = Unit

    // ---- simulación
    fun swapBattery(percent: Double) { require(!flying) { "Aterriza antes de cambiar la batería" }; battery = percent }

    fun advance(seconds: Double, step: Double = 0.5) {
        var left = seconds
        while (left > 1e-9) {
            val dt = min(step, left); left -= dt
            simMs += (dt * 1000).toLong()
            if (flying) battery = (battery - drainPercentPerMin * dt / 60.0).coerceAtLeast(0.0)
            when {
                missionState == MissionState.RUNNING -> flyPlan(dt)
                missionState == MissionState.RETURNING_HOME || autoHome -> flyHome(dt)
            }
            emitTelemetry()
        }
    }

    private fun flyPlan(dtIn: Double) {
        val p = plan ?: return
        val wps = p.waypoints
        var dt = dtIn
        while (dt > 1e-9 && target < wps.size) {
            val w = wps[target]
            val tp = proj.toEnu(w.position)
            val dist = hypot(pos.dist(tp), w.heightAboveTakeoffM - alt)
            val prev = wps.getOrNull(target - 1)
            val sameLine = prev != null && prev.lineIndex == w.lineIndex
            val speed = if (sameLine) prev!!.speedMps else transitSpeedMps
            val travel = min(dt * speed, dist)
            if (dist > 1e-9) {
                val f = travel / dist
                heading = app.skyplan.core.model.azimuthDeg(pos, tp)
                pos = pos + (tp - pos) * f; alt += (w.heightAboveTakeoffM - alt) * f
            }
            if (sameLine) {
                val along = prev!!.distAlongLineM + pos.dist(proj.toEnu(prev.position))
                p.shots.filter { it.lineIndex == w.lineIndex && it.distAlongLineM <= along + 1e-6 }.forEach { captured += it.index }
            }
            dt -= if (speed > 0) travel / speed else dt
            if (travel >= dist - 1e-9) target++ else break
        }
        if (target >= wps.size) {
            // Termina la misión; el dron regresa solo (finishedAction = GO_HOME)
            autoHome = true; setState(MissionState.COMPLETED)
            eventListeners.toList().forEach { it.onEvent(MissionEvent.MissionFinished) }
        }
    }

    private fun flyHome(dt: Double) {
        if (!flying) return
        val d = pos.dist(Vec2(0.0, 0.0))
        val travel = min(dt * transitSpeedMps, d)
        if (d > 1e-9) { pos = pos + (Vec2(0.0, 0.0) - pos) * (travel / d); alt *= (1 - travel / d) }
        if (d - travel < 0.5) { pos = Vec2(0.0, 0.0); alt = 0.0; flying = false; autoHome = false }
    }

    private fun emitTelemetry() {
        val t = Telemetry(
            simMs, proj.toLatLng(pos), alt, 0.0, battery.roundToInt(), satellites, heading, true,
            target, captured.size, sdFreeMb, flying, rcBatteryPercent = 82,
        )
        telemetryListeners.toList().forEach { it.onTelemetry(t) }
    }

    private fun setState(s: MissionState) {
        if (missionState != s) { missionState = s; eventListeners.toList().forEach { it.onEvent(MissionEvent.StateChanged(s)) } }
    }
}
