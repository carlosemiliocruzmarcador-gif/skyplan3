package app.skyplan.core.drone

import app.skyplan.core.model.LatLng
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.model.Vec2
import app.skyplan.core.planner.FlightPlan
import app.skyplan.core.planner.WaypointRole
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PilotConfig(
    /** Velocidad en los tramos de tránsito entre líneas (sin fotos). */
    val transitSpeedMps: Double = 8.0,
    val maxAccelMps2: Double = 2.0,
    val brakeDecelMps2: Double = 1.5,
    /** Frenado al pausar / mantener posición (más enérgico que la aceleración normal). */
    val pauseDecelMps2: Double = 4.0,
    /** Velocidad máxima de corrección para mantener posición mientras espera. */
    val holdMaxSpeedMps: Double = 2.5,
    val stopRadiusM: Double = 1.5,
    val passRadiusM: Double = 3.0,
    val crossTrackGain: Double = 1.0,
    val maxCrossTrackCorrectionMps: Double = 2.0,
    val yawAlignToleranceDeg: Double = 8.0,
    /** Retardo entre ordenar la foto y que se tome; se adelanta el disparo velocidad × retardo. */
    val cameraLatencyS: Double = 0.35,
    val heightToleranceM: Double = 1.5,
)

/** Última medición del dron (la app la arma con el estado del controlador de vuelo). */
data class PilotInput(val timeMs: Long, val position: LatLng, val heightM: Double, val headingDeg: Double)

enum class PilotPhase { CLIMB, TRANSIT, ALIGN, LINE, PAUSED, FINISHED }

/** Orden para el virtual stick: velocidades en el suelo (norte/este), altura sobre el despegue y rumbo absoluto. */
data class StickCommand(
    val northMps: Double,
    val eastMps: Double,
    val targetHeightM: Double,
    /** -180..180, 0 = norte. */
    val yawDeg: Double,
    val gimbalPitchDeg: Double,
    /** Índice global de la foto que debe dispararse ahora (como mucho una por ciclo). */
    val shotToTrigger: Int?,
    val phase: PilotPhase,
    val targetWaypointIndex: Int,
    val finished: Boolean,
)

/**
 * Piloto "virtual stick": convierte un FlightPlan en órdenes de velocidad (como si movieras las palancas) para drones
 * sin misiones de waypoints nativas en el SDK (p. ej. Air 2S). Es lógica pura y se prueba en simulación.
 *
 * Comportamiento: sube a la altura del primer punto → vuela en tránsito → en cada línea espera a quedar alineado,
 * sigue la línea corrigiendo el error lateral, dispara las fotos por posición (adelantadas por la latencia de la cámara,
 * respetando el intervalo mínimo) → al final de la línea se detiene → siguiente línea. Al terminar el plan indica `finished`.
 */
class VirtualStickPilot(private val plan: FlightPlan, private val cfg: PilotConfig = PilotConfig()) {
    private val wps = plan.waypoints
    private val proj = LocalProjection(wps.first().position)
    private val enu: List<Vec2> = wps.map { proj.toEnu(it.position) }
    private val shotsByLine = plan.shots.groupBy { it.lineIndex }.mapValues { e -> e.value.sortedBy { it.distAlongLineM } }
    private val shotPtr = HashMap<Int, Int>()
    private val waypointShot: Map<Int, Int> = wps.filter { it.takePhoto }.mapNotNull { w ->
        plan.shots.firstOrNull { it.lineIndex == w.lineIndex && abs(it.distAlongLineM - w.distAlongLineM) < 0.5 }?.let { w.index to it.index }
    }.toMap()
    private val minShotMs = (plan.camera.minShotIntervalSec * 1000.0 * 1.03).toLong()

    var targetIndex = 0
        private set
    var phase = PilotPhase.CLIMB
        private set
    val firedShots = ArrayList<Int>()
    /** Fotos que tuvieron que esperar por el intervalo mínimo de la cámara. */
    var delayedShots = 0
        private set
    val finished: Boolean get() = phase == PilotPhase.FINISHED

    private var paused = false
    private var arrived = false
    private var vel = Vec2(0.0, 0.0)
    private var lastMs: Long? = null
    private var lastPhotoMs: Long? = null
    private var waypointPhotoDone = false

    fun pause() { paused = true }
    fun resume() { paused = false }

    private fun norm180(d: Double): Double { var x = ((d % 360.0) + 360.0) % 360.0; if (x > 180.0) x -= 360.0; return x }
    private fun angDiff(a: Double, b: Double) = abs(norm180(a - b))

    private fun canShoot(nowMs: Long) = lastPhotoMs?.let { nowMs - it >= minShotMs } ?: true

    private fun fire(nowMs: Long, idx: Int): Int { lastPhotoMs = nowMs; firedShots += idx; return idx }

    fun step(inp: PilotInput): StickCommand {
        val dt = lastMs?.let { ((inp.timeMs - it) / 1000.0).coerceIn(0.0, 0.5) } ?: 0.0
        lastMs = inp.timeMs
        val pos = proj.toEnu(inp.position)
        val w = wps[targetIndex]
        val pitch = w.gimbalPitchDeg
        fun out(v: Vec2, h: Double, yaw: Double, shot: Int? = null) =
            StickCommand(v.y, v.x, h, norm180(yaw), pitch, shot, phase, targetIndex, phase == PilotPhase.FINISHED)
        fun limit(desired: Vec2, accel: Double = cfg.maxAccelMps2): Vec2 {
            val dv = desired - vel
            val maxDv = accel * dt
            val n = dv.norm()
            vel = if (n <= maxDv || n < 1e-9) desired else vel + dv * (maxDv / n)
            return vel
        }

        if (phase == PilotPhase.FINISHED) { vel = Vec2(0.0, 0.0); return out(vel, w.heightAboveTakeoffM, inp.headingDeg) }
        if (paused) { val prev = phase; phase = PilotPhase.PAUSED; val v = limit(Vec2(0.0, 0.0), cfg.pauseDecelMps2); val c = out(v, inp.heightM, inp.headingDeg); phase = if (prev == PilotPhase.PAUSED) PilotPhase.TRANSIT else prev; return c }

        // 1) Subir a la altura del primer punto antes de moverse en horizontal
        if (phase == PilotPhase.CLIMB) {
            val h0 = wps.first().heightAboveTakeoffM
            if (inp.heightM >= h0 - cfg.heightToleranceM) phase = PilotPhase.TRANSIT
            else return out(limit(Vec2(0.0, 0.0)), h0, inp.headingDeg)
        }

        val tp = enu[targetIndex]
        val prev = wps.getOrNull(targetIndex - 1)
        val sameLine = prev != null && prev.lineIndex == w.lineIndex
        val stopWp = w.role != WaypointRole.LINE_MID
        val radius = if (stopWp) cfg.stopRadiusM else cfg.passRadiusM
        val toT = tp - pos
        val dist = toT.norm()

        // 2) Llegada al punto objetivo
        if (!arrived && dist <= radius && (!stopWp || vel.norm() < 2.0)) arrived = true
        if (arrived) {
            val needsYaw = w.role == WaypointRole.LINE_START || w.role == WaypointRole.ORBIT
            phase = PilotPhase.ALIGN
            val holdWanted = if (dist > cfg.holdMaxSpeedMps) toT * (cfg.holdMaxSpeedMps / dist) else toT   // vuelve al punto (ganancia 1), con tope
            val hold = limit(if (dist > 0.3) holdWanted else Vec2(0.0, 0.0), cfg.pauseDecelMps2)
            if (needsYaw && angDiff(inp.headingDeg, w.headingDeg) > cfg.yawAlignToleranceDeg) return out(hold, w.heightAboveTakeoffM, w.headingDeg)
            // foto en el waypoint (órbita / foto por waypoint)
            val wpShot = waypointShot[targetIndex]
            if (w.takePhoto && wpShot != null && !waypointPhotoDone) {
                if (!canShoot(inp.timeMs)) { delayedShots++; return out(hold, w.heightAboveTakeoffM, w.headingDeg) }
                waypointPhotoDone = true
                return out(hold, w.heightAboveTakeoffM, w.headingDeg, fire(inp.timeMs, wpShot))
            }
            // al final de la línea, vaciar las fotos pendientes antes de avanzar
            if (w.role == WaypointRole.LINE_END) {
                val list = shotsByLine[w.lineIndex].orEmpty(); val ptr = shotPtr[w.lineIndex] ?: 0
                if (ptr < list.size) {
                    if (!canShoot(inp.timeMs)) { delayedShots++; return out(hold, w.heightAboveTakeoffM, w.headingDeg) }
                    shotPtr[w.lineIndex] = ptr + 1
                    return out(hold, w.heightAboveTakeoffM, w.headingDeg, fire(inp.timeMs, list[ptr].index))
                }
            }
            if (targetIndex == wps.lastIndex) { phase = PilotPhase.FINISHED; vel = Vec2(0.0, 0.0); return out(vel, w.heightAboveTakeoffM, inp.headingDeg) }
            targetIndex++; arrived = false; waypointPhotoDone = false
            return step(inp)    // recalcula con el nuevo objetivo (dt = 0, sin doble aceleración)
        }

        // 3) Navegación hacia el objetivo
        val approach = if (stopWp) min(1.0e9, max(0.5, sqrt(2.0 * cfg.brakeDecelMps2 * max(0.0, dist - radius * 0.5)))) else Double.MAX_VALUE
        if (sameLine) {
            phase = PilotPhase.LINE
            val a = enu[targetIndex - 1]
            val seg = tp - a
            val segLen = seg.norm()
            val d = if (segLen < 1e-9) Vec2(0.0, 0.0) else seg * (1.0 / segLen)
            val rel = pos - a
            val s = rel dot d
            val cross = rel - d * s
            val cruise = prev!!.speedMps
            val vAlong = min(cruise, approach)
            val corr = cross * (-cfg.crossTrackGain)
            val corrN = corr.norm()
            val corrLimited = if (corrN > cfg.maxCrossTrackCorrectionMps) corr * (cfg.maxCrossTrackCorrectionMps / corrN) else corr
            val desired = d * vAlong + corrLimited
            val yaw = prev.headingDeg
            val hTarget = prev.heightAboveTakeoffM + (w.heightAboveTakeoffM - prev.heightAboveTakeoffM) * (if (segLen < 1e-9) 1.0 else (s / segLen).coerceIn(0.0, 1.0))
            val v = limit(desired)
            // Foto por distancia: adelantada velocidad × latencia de cámara; solo con el rumbo ya alineado
            var shot: Int? = null
            val list = shotsByLine[w.lineIndex].orEmpty(); val ptr = shotPtr[w.lineIndex] ?: 0
            if (ptr < list.size && angDiff(inp.headingDeg, yaw) <= 15.0) {
                val along = prev.distAlongLineM + s
                val next = list[ptr]
                if (next.distAlongLineM <= along + v.norm() * cfg.cameraLatencyS) {
                    if (canShoot(inp.timeMs)) { shotPtr[w.lineIndex] = ptr + 1; shot = fire(inp.timeMs, next.index) } else delayedShots++
                }
            }
            return out(v, hTarget, yaw, shot)
        }
        // Tránsito (entre líneas o hacia el primer punto): rumbo ya orientado hacia la siguiente línea
        phase = PilotPhase.TRANSIT
        val dir = if (dist < 1e-9) Vec2(0.0, 0.0) else toT * (1.0 / dist)
        var speed = min(cfg.transitSpeedMps, approach)
        if (abs(inp.heightM - w.heightAboveTakeoffM) > 5.0) speed *= 0.4
        return out(limit(dir * speed), w.heightAboveTakeoffM, if (w.role == WaypointRole.LINE_START || w.role == WaypointRole.ORBIT) w.headingDeg else inp.headingDeg)
    }
}

/**
 * Prueba de ejes ANTES de la misión: se ordena una velocidad hacia el norte con la convención asumida y se mira hacia dónde
 * se movió realmente el dron. Si los ejes están intercambiados lo detecta; si el movimiento no es coherente, aborta.
 */
object AxisProbe {
    enum class Mapping { NORMAL, SWAPPED }
    sealed interface Result {
        data class Ok(val mapping: Mapping) : Result
        data class Abort(val reason: String) : Result
    }

    /** [displacement] = (este, norte) medido tras ordenar «norte». */
    fun evaluate(displacement: Vec2, minMoveM: Double = 0.8): Result {
        val d = displacement.norm()
        if (d < minMoveM) return Result.Abort("El dron no respondió al virtual stick (se movió %.1f m). Comprueba modo P, GPS y que vuela estable.".format(java.util.Locale.ROOT, d))
        val az = Math.toDegrees(Math.atan2(displacement.x, displacement.y))      // 0° = norte, 90° = este
        return when {
            abs(az) <= 25.0 -> Result.Ok(Mapping.NORMAL)
            abs(az - 90.0) <= 25.0 -> Result.Ok(Mapping.SWAPPED)
            else -> Result.Abort("Los ejes del virtual stick no coinciden (rumbo medido %.0f° en vez de 0°). Misión cancelada por seguridad.".format(java.util.Locale.ROOT, az))
        }
    }
}
