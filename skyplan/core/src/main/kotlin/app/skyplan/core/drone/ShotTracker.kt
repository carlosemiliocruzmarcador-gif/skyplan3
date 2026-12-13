package app.skyplan.core.drone

import app.skyplan.core.model.LatLng
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.planner.FlightPlan
import kotlin.math.max

/**
 * Estima, de forma determinista y sin depender de eventos de la cámara, cuál fue la última foto
 * capturada a partir del waypoint objetivo y la posición. Es conservador (compensa ~1 m de latencia):
 * ante la duda prefiere repetir una foto a dejar un hueco.
 */
object ShotTracker {
    private const val LAG_M = 1.0

    /** Índice GLOBAL de la última foto capturada, o (primera del plan − 1) si aún no hay ninguna. */
    fun lastShotIndex(plan: FlightPlan, targetWaypointIndex: Int, position: LatLng?): Int {
        val shots = plan.shots
        val wps = plan.waypoints
        if (shots.isEmpty() || wps.isEmpty()) return -1
        val base = shots.first().index - 1
        val t = targetWaypointIndex
        if (t <= 0) return base
        if (t >= wps.size) return shots.last().index

        val prev = wps[t - 1]
        val target = wps[t]
        fun lastOfLinesUpTo(line: Int) = shots.filter { it.lineIndex <= line }.maxOfOrNull { it.index } ?: base

        if (prev.lineIndex != target.lineIndex) return lastOfLinesUpTo(prev.lineIndex)   // en tránsito entre líneas

        val proj = LocalProjection(prev.position)
        val a = proj.toEnu(prev.position)
        val b = proj.toEnu(target.position)
        val segLen = a.dist(b)
        val along = if (position == null || segLen < 1e-6) 0.0 else {
            val ab = b - a
            (((proj.toEnu(position) - a) dot ab) / segLen).coerceIn(0.0, segLen)
        }
        val s = prev.distAlongLineM + along - LAG_M
        val onLine = shots.filter { it.lineIndex == target.lineIndex && it.distAlongLineM <= s }
        return max(onLine.maxOfOrNull { it.index } ?: lastOfLinesUpTo(target.lineIndex - 1), base)
    }
}
