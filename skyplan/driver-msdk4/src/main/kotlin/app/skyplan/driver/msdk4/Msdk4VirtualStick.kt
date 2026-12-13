package app.skyplan.driver.msdk4

// Ejecución de la misión por "virtual stick" para drones sin waypoints nativos en el SDK v4 (Air 2S, Mavic Air 2, Mini…).
// Todas las llamadas de DJI usadas aquí están verificadas contra la referencia oficial de la API v4 y el sample de DJI;
// no se ha compilado ni probado con el SDK real. La lógica de vuelo (VirtualStickPilot) sí está probada en simulación.

import app.skyplan.core.drone.AxisProbe
import app.skyplan.core.drone.PilotConfig
import app.skyplan.core.drone.PilotInput
import app.skyplan.core.drone.PilotPhase
import app.skyplan.core.drone.StickCommand
import app.skyplan.core.drone.VirtualStickPilot
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.planner.FlightPlan
import dji.common.camera.SettingsDefinitions
import dji.common.error.DJIError
import dji.common.flightcontroller.virtualstick.FlightControlData
import dji.common.flightcontroller.virtualstick.FlightCoordinateSystem
import dji.common.flightcontroller.virtualstick.RollPitchControlMode
import dji.common.flightcontroller.virtualstick.VerticalControlMode
import dji.common.flightcontroller.virtualstick.YawControlMode
import dji.common.gimbal.Rotation
import dji.common.gimbal.RotationMode
import dji.sdk.camera.Camera
import dji.sdk.flightcontroller.FlightController
import dji.sdk.gimbal.Gimbal
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

internal class Msdk4VirtualStick(
    private val fc: FlightController,
    private val camera: Camera?,
    private val gimbal: Gimbal?,
    private val plan: FlightPlan,
    /** Última medición del dron (con su hora); null si todavía no hay. */
    private val state: () -> PilotInput?,
    private val listener: Listener,
) {
    interface Listener {
        fun onTarget(index: Int)
        fun onPhotoCommanded()
        fun onFinished()
        fun onError(message: String)
    }

    private val pilot = VirtualStickPilot(plan, PilotConfig(cameraLatencyS = 0.4, transitSpeedMps = 7.0))
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var ticker: ScheduledFuture<*>? = null
    @Volatile private var mapping = AxisProbe.Mapping.NORMAL
    @Volatile private var active = false
    private var staleTicks = 0

    private suspend fun pause(ms: Long) = suspendCoroutine<Unit> { c -> scheduler.schedule({ c.resume(Unit) }, ms, TimeUnit.MILLISECONDS) }

    /** Orden de velocidad. OJO: en la API de DJI `pitch` es la velocidad en el eje Y (este) y `roll` en el eje X (norte) en marco GROUND. */
    private fun send(northMps: Double, eastMps: Double, yawDeg: Double, heightM: Double) {
        val (pitchArg, rollArg) = if (mapping == AxisProbe.Mapping.NORMAL) eastMps to northMps else northMps to eastMps
        fc.sendVirtualStickFlightControlData(
            FlightControlData(pitchArg.toFloat(), rollArg.toFloat(), yawDeg.toFloat(), heightM.coerceIn(1.5, 150.0).toFloat()), null,
        )
    }

    /** Configura el virtual stick, deja la cámara en modo foto, orienta el gimbal y comprueba los ejes. */
    suspend fun start(): Result<Unit> {
        val first = state() ?: return Result.failure(IllegalStateException("Sin telemetría del dron todavía"))
        fc.setRollPitchControlMode(RollPitchControlMode.VELOCITY)
        fc.setYawControlMode(YawControlMode.ANGLE)
        fc.setVerticalControlMode(VerticalControlMode.POSITION)
        fc.setRollPitchCoordinateSystem(FlightCoordinateSystem.GROUND)
        fc.setVirtualStickAdvancedModeEnabled(true)
        val enableErr = suspendCoroutine<DJIError?> { c -> fc.setVirtualStickModeEnabled(true) { err -> c.resume(err) } }
        if (enableErr != null) return Result.failure(IllegalStateException("No se pudo activar el virtual stick: ${enableErr.description}. ¿Mando en modo P?"))

        camera?.let { cam ->
            suspendCoroutine<DJIError?> { c -> cam.setMode(SettingsDefinitions.CameraMode.SHOOT_PHOTO) { c.resume(it) } }
                ?.let { return fail("Cámara: ${it.description}") }
            suspendCoroutine<DJIError?> { c -> cam.setShootPhotoMode(SettingsDefinitions.ShootPhotoMode.SINGLE) { c.resume(it) } }
        }
        gimbal?.rotate(Rotation.Builder().mode(RotationMode.ABSOLUTE_ANGLE).pitch(plan.waypoints.first().gimbalPitchDeg.toFloat()).build(), null)

        // Subir a una altura segura ANTES de la prueba de ejes (no probar a 1 m del suelo)
        val probeH = plan.waypoints.first().heightAboveTakeoffM.coerceIn(6.0, 15.0)
        var tries = 0
        while (tries++ < 300) {                        // hasta 30 s
            val s0 = state() ?: first
            if (s0.heightM >= probeH - 1.0) break
            send(0.0, 0.0, s0.headingDeg, probeH); pause(100)
        }
        if ((state()?.heightM ?: 0.0) < probeH - 1.0) return fail("El dron no alcanzó la altura de prueba (${probeH.toInt()} m).")

        // Prueba de ejes: 2 s hacia el norte a 1,5 m/s manteniendo altura y rumbo
        val proj = LocalProjection(first.position)
        val p0 = proj.toEnu(first.position)
        repeat(20) { val s = state() ?: first; send(1.5, 0.0, s.headingDeg, s.heightM); pause(100) }
        repeat(15) { val s = state() ?: first; send(0.0, 0.0, s.headingDeg, s.heightM); pause(100) }
        val last = state() ?: first
        when (val r = AxisProbe.evaluate(proj.toEnu(last.position) - p0)) {
            is AxisProbe.Result.Ok -> mapping = r.mapping
            is AxisProbe.Result.Abort -> return fail(r.reason)
        }

        active = true
        ticker = scheduler.scheduleWithFixedDelay({ try { tick() } catch (e: Exception) { abort("Error en el piloto: ${e.message}") } }, 0, 100, TimeUnit.MILLISECONDS)
        return Result.success(Unit)
    }

    private fun fail(msg: String): Result<Unit> { fc.setVirtualStickModeEnabled(false) { }; return Result.failure(IllegalStateException(msg)) }

    private fun tick() {
        if (!active) return
        val s = state()
        // Telemetría vieja (> 1,5 s): mantener posición y, si dura, abortar
        if (s == null || System.currentTimeMillis() - s.timeMs > 1500) {
            send(0.0, 0.0, 0.0, 0.0.coerceAtLeast(1.5)); if (++staleTicks > 40) abort("Sin telemetría del dron durante 4 s: misión detenida (el dron mantiene posición)."); return
        }
        staleTicks = 0
        val cmd: StickCommand = pilot.step(s)
        send(cmd.northMps, cmd.eastMps, cmd.yawDeg, cmd.targetHeightM)
        listener.onTarget(cmd.targetWaypointIndex)
        if (cmd.shotToTrigger != null) { camera?.startShootPhoto { err -> if (err != null) listener.onError("Foto: ${err.description}") }; listener.onPhotoCommanded() }
        if (cmd.phase == PilotPhase.FINISHED) { shutdown(); listener.onFinished() }
    }

    fun pausePilot() = pilot.pause()
    fun resumePilot() = pilot.resume()

    fun abort(message: String) { shutdown(); listener.onError(message) }

    /** Detiene las órdenes y devuelve el control al piloto. */
    fun shutdown() {
        active = false
        ticker?.cancel(false)
        try { fc.sendVirtualStickFlightControlData(FlightControlData(0f, 0f, 0f, 0f), null) } catch (_: Exception) { }
        fc.setVirtualStickModeEnabled(false) { }
    }

    fun release() { shutdown(); scheduler.shutdown() }
}
