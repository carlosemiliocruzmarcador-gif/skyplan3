package app.skyplan.core.drone

import app.skyplan.core.camera.CameraProfile
import app.skyplan.core.model.LatLng
import app.skyplan.core.planner.*

/**
 * Serialización de FlightPlan a texto tabulado (para columna TEXT de SQLite). Sin dependencias (org.json no
 * existe en JVM puro). Los dobles usan toString()/toDouble(): ida y vuelta exacta.
 */
object PlanCodec {
    private const val MAGIC = "SKYPLAN-PLAN\t1"

    fun encode(p: FlightPlan): String {
        val sb = StringBuilder().append(MAGIC).append('\n')
        fun line(vararg f: Any?) { sb.append(f.joinToString("\t") { esc(it?.toString() ?: "-") }).append('\n') }
        val c = p.camera
        line("kind", p.kind); line("shotMode", p.shotMode)
        line("camera", c.id, c.displayName, c.sensorWidthMm, c.sensorHeightMm, c.focalLengthMm, c.imageWidthPx,
            c.imageHeightPx, c.minShotIntervalSec, c.maxCruiseSpeedMps, c.notes)
        line("meta", p.meta.turnPenaltyS, p.meta.transitSpeedMps, p.meta.batteryUsableMin)
        line("takeoff", p.takeoff?.lat, p.takeoff?.lng)
        line("takeoffGround", p.takeoffGroundElevationM)
        line("heading", p.flightHeadingDeg)
        val s = p.stats
        line("stats", s.gsdCm, s.aglM, s.footprintAcrossM, s.footprintAlongM, s.lineSpacingM, s.shotSpacingM, s.cruiseSpeedMps,
            s.speedLimitedBy, s.lineCount, s.waypointCount, s.photoCount, s.surveyDistanceM, s.totalDistanceM, s.durationS, s.batteriesNeeded)
        p.warnings.forEach { line("warning", it) }
        p.waypoints.forEach { w ->
            line("wp", w.index, w.position.lat, w.position.lng, w.role, w.lineIndex, w.distAlongLineM, w.groundElevationM, w.aglM,
                w.heightAboveTakeoffM, w.speedMps, w.headingDeg, w.gimbalPitchDeg, w.takePhoto, w.photoIntervalToNextM)
        }
        p.shots.forEach { s2 ->
            line("shot", s2.index, s2.position.lat, s2.position.lng, s2.heightAboveTakeoffM, s2.lineIndex, s2.distAlongLineM, s2.headingDeg)
        }
        return sb.toString()
    }

    fun decode(text: String): FlightPlan {
        val lines = text.split('\n').filter { it.isNotEmpty() }
        require(lines.firstOrNull() == MAGIC) { "Formato de plan desconocido" }
        var kind = PlanKind.AREA; var shotMode = ShotMode.DISTANCE_INTERVAL
        lateinit var camera: CameraProfile; lateinit var meta: PlanMeta; lateinit var stats: MissionStats
        var takeoff: LatLng? = null; var takeoffGround: Double? = null; var heading: Double? = null
        val warnings = ArrayList<String>(); val wps = ArrayList<Waypoint>(); val shots = ArrayList<ShotPoint>()
        fun d(s: String) = s.toDouble()
        fun dn(s: String) = if (s == "-") null else s.toDouble()
        for (l in lines.drop(1)) {
            val f = l.split('\t').map(::unesc)
            when (f[0]) {
                "kind" -> kind = PlanKind.valueOf(f[1])
                "shotMode" -> shotMode = ShotMode.valueOf(f[1])
                "camera" -> camera = CameraProfile(f[1], f[2], d(f[3]), d(f[4]), d(f[5]), f[6].toInt(), f[7].toInt(), d(f[8]), d(f[9]), f[10])
                "meta" -> meta = PlanMeta(d(f[1]), d(f[2]), dn(f[3]))
                "takeoff" -> takeoff = if (f[1] == "-") null else LatLng(d(f[1]), d(f[2]))
                "takeoffGround" -> takeoffGround = dn(f[1])
                "heading" -> heading = dn(f[1])
                "stats" -> stats = MissionStats(d(f[1]), d(f[2]), d(f[3]), d(f[4]), d(f[5]), d(f[6]), d(f[7]), SpeedLimit.valueOf(f[8]),
                    f[9].toInt(), f[10].toInt(), f[11].toInt(), d(f[12]), d(f[13]), d(f[14]), if (f[15] == "-") null else f[15].toInt())
                "warning" -> warnings += f[1]
                "wp" -> wps += Waypoint(f[1].toInt(), LatLng(d(f[2]), d(f[3])), WaypointRole.valueOf(f[4]), f[5].toInt(), d(f[6]), dn(f[7]),
                    d(f[8]), d(f[9]), d(f[10]), d(f[11]), d(f[12]), f[13].toBoolean(), dn(f[14]))
                "shot" -> shots += ShotPoint(f[1].toInt(), LatLng(d(f[2]), d(f[3])), d(f[4]), f[5].toInt(), d(f[6]), d(f[7]))
            }
        }
        return FlightPlan(kind, camera, shotMode, wps, shots, stats, meta, takeoff, takeoffGround, heading, warnings)
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
    private fun unesc(s: String): String {
        if ('\\' !in s) return s
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { sb.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 }
            else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
