package app.skyplan.wpml

import app.skyplan.core.model.LocalProjection
import app.skyplan.core.planner.*
import app.skyplan.wpml.XmlWriter.Companion.f
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Genera paquetes KMZ en formato DJI WPML (`wpmz/template.kml` + `wpmz/waylines.wpml`) desde un FlightPlan.
 * Alturas en modo `relativeToStartPoint`: el dron debe despegar a la cota del punto de despegue planificado
 * (o compensa con [WpmlExportOptions.heightOffsetM]).
 */
object WpmlExporter {
    private const val NS_KML = "http://www.opengis.net/kml/2.2"
    private const val NS_WPML = "http://www.dji.com/wpmz/1.0.6"

    fun export(plan: FlightPlan, o: WpmlExportOptions): List<WpmlMission> {
        require(plan.waypoints.isNotEmpty()) { "El plan no tiene waypoints" }
        require(o.maxWaypointsPerMission >= 2) { "maxWaypointsPerMission >= 2" }
        val parts = split(plan.waypoints, o.maxWaypointsPerMission)
        val base = sanitize(o.missionName)
        return parts.mapIndexed { i, slice ->
            val wps = slice.mapIndexed { k, w -> w.copy(index = k) }
            val name = if (parts.size > 1) "${base}_part${i + 1}of${parts.size}" else base
            val groups = actionGroups(wps, o)
            val template = templateKml(plan, wps, groups, o)
            val waylines = waylinesWpml(plan, wps, groups, o)
            WpmlMission("$name.kmz", zip(template, waylines, o.clockMs()), template, waylines, wps.size)
        }
    }

    /** Comprobación estructural mínima: XML bien formado y entradas del ZIP presentes. */
    fun validate(m: WpmlMission) {
        for (xml in listOf(m.templateKml, m.waylinesWpml)) {
            val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            f.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        }
        val names = java.util.zip.ZipInputStream(ByteArrayInputStream(m.kmz)).use { z ->
            generateSequence { z.nextEntry }.map { it.name }.toList()
        }
        require(names.containsAll(listOf("wpmz/template.kml", "wpmz/waylines.wpml"))) { "KMZ incompleto: $names" }
    }

    fun writeAll(dir: File, missions: List<WpmlMission>): List<File> {
        dir.mkdirs()
        return missions.map { File(dir, it.fileName).also { f -> f.writeBytes(it.kmz) } }
    }

    // ------------------------------------------------------------------ división por límite de waypoints
    internal fun split(all: List<Waypoint>, max: Int): List<List<Waypoint>> = WaypointChunker.split(all, max)

    // ------------------------------------------------------------------ grupos de acciones
    private sealed interface Act {
        data object Photo : Act
        data class Gimbal(val pitchDeg: Double) : Act
    }

    private class Group(
        val id: Int, val start: Int, val end: Int,
        val trigger: String, val triggerParam: Double?, val actions: List<Act>,
    )

    private fun actionGroups(s: List<Waypoint>, o: WpmlExportOptions): List<Group> {
        val out = ArrayList<Group>()
        var gid = 0
        var lastPitch: Double? = null
        var i = 0
        while (i < s.size) {
            val w = s[i]
            val acts = ArrayList<Act>()
            if (lastPitch == null || abs(lastPitch - w.gimbalPitchDeg) > 0.01) {
                acts += Act.Gimbal(w.gimbalPitchDeg); lastPitch = w.gimbalPitchDeg
            }
            val interval = w.photoIntervalToNextM
            if (interval != null) {
                var j = i
                while (j < s.size && s[j].photoIntervalToNextM != null && s[j].lineIndex == w.lineIndex) j++
                val end = if (j < s.size && s[j].lineIndex == w.lineIndex) j else j - 1
                if (o.photoAtLineStart || end == i) acts += Act.Photo
                if (acts.isNotEmpty()) out += Group(gid++, i, i, "reachPoint", null, acts)
                if (end > i) out += Group(gid++, i, end, "multipleDistance", interval, listOf(Act.Photo))
                i = j
            } else {
                if (w.takePhoto) acts += Act.Photo
                if (acts.isNotEmpty()) out += Group(gid++, i, i, "reachPoint", null, acts)
                i++
            }
        }
        return out
    }

    private fun writeGroup(w: XmlWriter, g: Group, o: WpmlExportOptions) {
        w.block("wpml:actionGroup") {
            w.leaf("wpml:actionGroupId", g.id)
            w.leaf("wpml:actionGroupStartIndex", g.start)
            w.leaf("wpml:actionGroupEndIndex", g.end)
            w.leaf("wpml:actionGroupMode", "sequence")
            w.block("wpml:actionTrigger") {
                w.leaf("wpml:actionTriggerType", g.trigger)
                g.triggerParam?.let { w.leaf("wpml:actionTriggerParam", f(it, 1)) }
            }
            g.actions.forEachIndexed { idx, a ->
                w.block("wpml:action") {
                    w.leaf("wpml:actionId", idx)
                    when (a) {
                        Act.Photo -> {
                            w.leaf("wpml:actionActuatorFunc", "takePhoto")
                            w.block("wpml:actionActuatorFuncParam") {
                                w.leaf("wpml:payloadPositionIndex", o.drone.payloadPositionIndex)
                                w.leaf("wpml:useGlobalPayloadLensIndex", 0)
                                w.leaf("wpml:payloadLensIndex", o.drone.lensIndex)
                            }
                        }
                        is Act.Gimbal -> {
                            w.leaf("wpml:actionActuatorFunc", "gimbalRotate")
                            w.block("wpml:actionActuatorFuncParam") {
                                w.leaf("wpml:gimbalHeadingYawBase", "north")
                                w.leaf("wpml:gimbalRotateMode", "absoluteAngle")
                                w.leaf("wpml:gimbalPitchRotateEnable", 1)
                                w.leaf("wpml:gimbalPitchRotateAngle", f(a.pitchDeg, 1))
                                w.leaf("wpml:gimbalRollRotateEnable", 0)
                                w.leaf("wpml:gimbalRollRotateAngle", 0)
                                w.leaf("wpml:gimbalYawRotateEnable", 0)
                                w.leaf("wpml:gimbalYawRotateAngle", 0)
                                w.leaf("wpml:gimbalRotateTimeEnable", 0)
                                w.leaf("wpml:gimbalRotateTime", 0)
                                w.leaf("wpml:payloadPositionIndex", o.drone.payloadPositionIndex)
                            }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ piezas comunes
    private fun missionConfig(w: XmlWriter, o: WpmlExportOptions) = w.block("wpml:missionConfig") {
        w.leaf("wpml:flyToWaylineMode", "safely")
        w.leaf("wpml:finishAction", o.finishAction.xml)
        w.leaf("wpml:exitOnRCLost", "executeLostAction")
        w.leaf("wpml:executeRCLostAction", o.rcLostAction.xml)
        w.leaf("wpml:takeOffSecurityHeight", f(o.takeOffSecurityHeightM, 1))
        w.leaf("wpml:globalTransitionalSpeed", f(o.globalTransitionalSpeedMps, 1))
        w.block("wpml:droneInfo") {
            w.leaf("wpml:droneEnumValue", o.drone.droneEnumValue)
            w.leaf("wpml:droneSubEnumValue", o.drone.droneSubEnumValue)
        }
        w.block("wpml:payloadInfo") {
            w.leaf("wpml:payloadEnumValue", o.drone.payloadEnumValue)
            w.leaf("wpml:payloadSubEnumValue", o.drone.payloadSubEnumValue)
            w.leaf("wpml:payloadPositionIndex", o.drone.payloadPositionIndex)
        }
    }

    private fun coord(w: XmlWriter, wp: Waypoint) = w.block("Point") {
        w.leaf("coordinates", "${f(wp.position.lng, 8)},${f(wp.position.lat, 8)}")
    }

    private fun height(wp: Waypoint, o: WpmlExportOptions) = wp.heightAboveTakeoffM + o.heightOffsetM

    private fun normalize180(deg: Double): Double { var d = ((deg % 360.0) + 360.0) % 360.0; if (d > 180.0) d -= 360.0; return d }

    private fun headingParam(w: XmlWriter, tag: String, wp: Waypoint) = w.block(tag) {
        val explicit = wp.role == WaypointRole.ORBIT
        w.leaf("wpml:waypointHeadingMode", if (explicit) "smoothTransition" else "followWayline")
        w.leaf("wpml:waypointHeadingAngle", f(if (explicit) normalize180(wp.headingDeg) else 0.0, 1))
        w.leaf("wpml:waypointPoiPoint", "0.000000,0.000000,0.000000")
        w.leaf("wpml:waypointHeadingAngleEnable", if (explicit) 1 else 0)
        w.leaf("wpml:waypointHeadingPathMode", "followBadArc")
    }

    private fun turnParam(w: XmlWriter, wp: Waypoint) = w.block("wpml:waypointTurnParam") {
        // Giro con parada en extremos de línea/órbita; paso continuo en waypoints intermedios (terreno).
        val mid = wp.role == WaypointRole.LINE_MID
        w.leaf("wpml:waypointTurnMode", if (mid) "toPointAndPassWithContinuityCurvature" else "toPointAndStopWithDiscontinuityCurvature")
        w.leaf("wpml:waypointTurnDampingDist", if (mid) "0.2" else "0")
    }

    private fun distanceAndDuration(plan: FlightPlan, s: List<Waypoint>): Pair<Double, Double> {
        val proj = LocalProjection(s.first().position)
        val enu = s.map { proj.toEnu(it.position) }
        var dist = 0.0; var time = 0.0
        for (i in 0 until s.size - 1) {
            val d = hypot(enu[i].dist(enu[i + 1]), s[i + 1].heightAboveTakeoffM - s[i].heightAboveTakeoffM)
            dist += d
            time += d / (if (s[i].lineIndex == s[i + 1].lineIndex) s[i].speedMps else plan.meta.transitSpeedMps)
        }
        return dist to time
    }

    // ------------------------------------------------------------------ template.kml
    private fun templateKml(plan: FlightPlan, s: List<Waypoint>, groups: List<Group>, o: WpmlExportOptions): String {
        val w = XmlWriter()
        val now = o.clockMs()
        w.header()
        w.open("kml xmlns=\"$NS_KML\" xmlns:wpml=\"$NS_WPML\"")
        w.open("Document")
        w.leaf("wpml:author", o.author)
        w.leaf("wpml:createTime", now)
        w.leaf("wpml:updateTime", now)
        missionConfig(w, o)
        w.block("Folder") {
            w.leaf("wpml:templateType", "waypoint")
            w.leaf("wpml:templateId", 0)
            w.block("wpml:waylineCoordinateSysParam") {
                w.leaf("wpml:coordinateMode", "WGS84")
                w.leaf("wpml:heightMode", "relativeToStartPoint")
            }
            w.leaf("wpml:autoFlightSpeed", f(s.first().speedMps, 1))
            w.leaf("wpml:globalHeight", f(height(s.first(), o), 1))
            w.leaf("wpml:caliFlightEnable", 0)
            w.leaf("wpml:gimbalPitchMode", "usePointSetting")
            w.block("wpml:globalWaypointHeadingParam") {
                w.leaf("wpml:waypointHeadingMode", "followWayline")
                w.leaf("wpml:waypointHeadingAngle", 0)
                w.leaf("wpml:waypointPoiPoint", "0.000000,0.000000,0.000000")
                w.leaf("wpml:waypointHeadingPathMode", "followBadArc")
            }
            w.leaf("wpml:globalWaypointTurnMode", "toPointAndStopWithDiscontinuityCurvature")
            w.leaf("wpml:globalUseStraightLine", 1)
            for (wp in s) w.block("Placemark") {
                coord(w, wp)
                w.leaf("wpml:index", wp.index)
                w.leaf("wpml:ellipsoidHeight", f(height(wp, o)))
                w.leaf("wpml:height", f(height(wp, o)))
                w.leaf("wpml:useGlobalHeight", 0)
                w.leaf("wpml:useGlobalSpeed", 0)
                w.leaf("wpml:waypointSpeed", f(wp.speedMps, 1))
                w.leaf("wpml:useGlobalHeadingParam", 0)
                headingParam(w, "wpml:waypointHeadingParam", wp)
                w.leaf("wpml:useGlobalTurnParam", 0)
                turnParam(w, wp)
                w.leaf("wpml:useStraightLine", 1)
                w.leaf("wpml:gimbalPitchAngle", f(wp.gimbalPitchDeg, 1))
                groups.filter { it.start == wp.index }.forEach { writeGroup(w, it, o) }
            }
        }
        w.close("Document")
        w.close("kml")
        return w.toString()
    }

    // ------------------------------------------------------------------ waylines.wpml
    private fun waylinesWpml(plan: FlightPlan, s: List<Waypoint>, groups: List<Group>, o: WpmlExportOptions): String {
        val w = XmlWriter()
        val (dist, dur) = distanceAndDuration(plan, s)
        w.header()
        w.open("kml xmlns=\"$NS_KML\" xmlns:wpml=\"$NS_WPML\"")
        w.open("Document")
        missionConfig(w, o)
        w.block("Folder") {
            w.leaf("wpml:templateId", 0)
            w.leaf("wpml:executeHeightMode", "relativeToStartPoint")
            w.leaf("wpml:waylineId", 0)
            w.leaf("wpml:distance", f(dist, 1))
            w.leaf("wpml:duration", f(dur, 1))
            w.leaf("wpml:autoFlightSpeed", f(s.first().speedMps, 1))
            for (wp in s) w.block("Placemark") {
                coord(w, wp)
                w.leaf("wpml:index", wp.index)
                w.leaf("wpml:executeHeight", f(height(wp, o)))
                w.leaf("wpml:waypointSpeed", f(wp.speedMps, 1))
                headingParam(w, "wpml:waypointHeadingParam", wp)
                turnParam(w, wp)
                w.leaf("wpml:useStraightLine", 1)
                groups.filter { it.start == wp.index }.forEach { writeGroup(w, it, o) }
            }
        }
        w.close("Document")
        w.close("kml")
        return w.toString()
    }

    // ------------------------------------------------------------------ utilidades
    private fun zip(template: String, waylines: String, timeMs: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, text) in listOf("wpmz/template.kml" to template, "wpmz/waylines.wpml" to waylines)) {
                z.putNextEntry(ZipEntry(name).apply { time = timeMs })
                z.write(text.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun sanitize(n: String) = n.trim().replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').ifEmpty { "skyplan" }.take(60)
}

/** Ubicación observada (comunidad) donde DJI Fly guarda sus misiones de waypoints; confírmala en tu versión. */
object FlyInjection {
    fun targetRelativePath(missionUuid: String) = "Android/data/dji.go.v5/files/waypoint/$missionUuid/$missionUuid.kmz"
}
