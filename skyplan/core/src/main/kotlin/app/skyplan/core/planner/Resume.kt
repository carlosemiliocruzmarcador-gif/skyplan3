package app.skyplan.core.planner

/**
 * Multi-batería: genera el plan restante tras haber capturado la foto [lastShotIndex] (índice global).
 * El nuevo primer waypoint se coloca EXACTAMENTE en la posición de la siguiente foto, con su altura
 * interpolada, y la misión continúa por el resto de la línea y las líneas siguientes.
 * Devuelve null si la misión ya está completa.
 *
 * Los índices de ShotPoint se conservan (globales); los de Waypoint se reindexan desde 0.
 * El despegue se asume en el mismo punto (el piloto cambia batería y vuelve a despegar de allí).
 */
fun FlightPlan.resumeAfterShot(lastShotIndex: Int): FlightPlan? {
    val next = shots.firstOrNull { it.index == lastShotIndex + 1 } ?: return null
    val line = waypoints.filter { it.lineIndex == next.lineIndex }.sortedBy { it.distAlongLineM }
    val prev = line.lastOrNull { it.distAlongLineM <= next.distAlongLineM + EPS } ?: line.first()
    val following = line.filter { it.distAlongLineM > next.distAlongLineM + EPS }
    val atEvery = shotMode == ShotMode.AT_EVERY_WAYPOINT
    val first = prev.copy(
        position = next.position, role = if (kind == PlanKind.ORBIT) WaypointRole.ORBIT else WaypointRole.LINE_START,
        distAlongLineM = next.distAlongLineM, groundElevationM = null,
        heightAboveTakeoffM = next.heightAboveTakeoffM, headingDeg = next.headingDeg,
        takePhoto = atEvery || following.isEmpty(),
        photoIntervalToNextM = if (!atEvery && following.isNotEmpty()) prev.photoIntervalToNextM else null,
    )
    val rest = waypoints.filter { it.lineIndex > next.lineIndex }
    val newWps = (listOf(first) + following + rest).mapIndexed { i, w -> w.copy(index = i) }
    val newShots = shots.filter { it.index >= next.index }
    return copy(
        waypoints = newWps, shots = newShots,
        stats = recomputeStats(stats, newWps, newShots, takeoff, meta),
        warnings = warnings + "Plan reanudado desde la foto #${next.index} (línea ${next.lineIndex}).",
    )
}

private const val EPS = 0.05
