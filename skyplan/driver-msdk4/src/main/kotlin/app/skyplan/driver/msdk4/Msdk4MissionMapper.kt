package app.skyplan.driver.msdk4

import app.skyplan.core.planner.Waypoint
import app.skyplan.core.planner.WaypointRole
import dji.common.mission.waypoint.WaypointAction
import dji.common.mission.waypoint.WaypointActionType
import dji.common.mission.waypoint.WaypointMission
import dji.common.mission.waypoint.WaypointMissionFinishedAction
import dji.common.mission.waypoint.WaypointMissionFlightPathMode
import dji.common.mission.waypoint.WaypointMissionGotoWaypointMode
import dji.common.mission.waypoint.WaypointMissionHeadingMode
import dji.common.mission.waypoint.WaypointTurnMode
import kotlin.math.roundToInt
import dji.common.mission.waypoint.Waypoint as DjiWaypoint

/** FlightPlan.waypoints → WaypointMission de MSDK v4 (límite duro del SDK: 99 waypoints por misión). */
internal object Msdk4MissionMapper {
    const val MAX_WAYPOINTS = 99

    fun build(ws: List<Waypoint>, lastChunk: Boolean): WaypointMission {
        require(ws.size in 2..MAX_WAYPOINTS) { "v4 admite 2..$MAX_WAYPOINTS waypoints por misión (recibidos ${ws.size})" }
        val explicitHeading = ws.any { it.role == WaypointRole.ORBIT }
        val list = ws.map { w ->
            DjiWaypoint(w.position.lat, w.position.lng, w.heightAboveTakeoffM.toFloat()).apply {
                speed = w.speedMps.toFloat()
                turnMode = WaypointTurnMode.CLOCKWISE
                if (explicitHeading) heading = ((((w.headingDeg + 180.0) % 360.0) + 360.0) % 360.0 - 180.0).roundToInt()
                if (w.role == WaypointRole.LINE_START || w.role == WaypointRole.ORBIT || w === ws.first())
                    addAction(WaypointAction(WaypointActionType.GIMBAL_PITCH, w.gimbalPitchDeg.roundToInt().coerceIn(-90, 30)))
                if (w.takePhoto) addAction(WaypointAction(WaypointActionType.START_TAKE_PHOTO, 0))
                // Disparo por distancia en el tramo que parte de este waypoint (0 = sin disparo: tránsito entre líneas)
                shootPhotoDistanceInterval = w.photoIntervalToNextM?.toFloat() ?: 0f
            }
        }
        return WaypointMission.Builder()
            .waypointList(list)
            .waypointCount(list.size)
            .autoFlightSpeed(ws.first().speedMps.toFloat())
            .maxFlightSpeed(15f)
            .finishedAction(if (lastChunk) WaypointMissionFinishedAction.GO_HOME else WaypointMissionFinishedAction.NO_ACTION)
            .flightPathMode(WaypointMissionFlightPathMode.NORMAL)
            .gotoFirstWaypointMode(WaypointMissionGotoWaypointMode.SAFELY)
            .headingMode(if (explicitHeading) WaypointMissionHeadingMode.USING_WAYPOINT_HEADING else WaypointMissionHeadingMode.AUTO)
            .setGimbalPitchRotationEnabled(true)
            .setExitMissionOnRCSignalLostEnabled(false)
            .repeatTimes(1)
            .build()
    }
}
