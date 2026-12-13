package app.skyplan.wpml

enum class FinishAction(val xml: String) {
    GO_HOME("goHome"), NO_ACTION("noAction"), AUTO_LAND("autoLand"), GOTO_FIRST_WAYPOINT("gotoFirstWaypoint")
}

enum class RcLostAction(val xml: String) { GO_BACK("goBack"), LANDING("landing"), HOVER("hover") }

/**
 * Identificadores de aeronave/payload dentro del KMZ (`wpml:droneInfo` / `wpml:payloadInfo`).
 *
 * IMPORTANTE: DJI solo documenta públicamente los de la línea Enterprise. Para Mavic 3, Air 3S y
 * Mini 5 Pro NO asumas valores: exporta una misión de prueba desde DJI Fly, descomprime el .kmz y
 * usa [fromWaylinesXml] para leer los valores reales (ground truth).
 */
data class WpmlDroneProfile(
    val displayName: String,
    val droneEnumValue: Int,
    val droneSubEnumValue: Int,
    val payloadEnumValue: Int,
    val payloadSubEnumValue: Int = 0,
    val payloadPositionIndex: Int = 0,
    val lensIndex: String = "wide",
    val verifiedAgainstFly: Boolean = false,
) {
    companion object {
        /** Mavic 3E según la tabla pública de DJI (Cloud API/WPML). Úsalo solo como punto de partida. */
        val MAVIC_3E_DOCUMENTED = WpmlDroneProfile("Mavic 3E (tabla DJI)", 77, 0, 66, 0)

        private fun grab(xml: String, tag: String): Int? =
            Regex("<wpml:$tag>\\s*(\\d+)\\s*</wpml:$tag>").find(xml)?.groupValues?.get(1)?.toInt()

        /** Lee droneInfo/payloadInfo de un waylines.wpml o template.kml exportado por DJI Fly. */
        fun fromWaylinesXml(xml: String, displayName: String, lensIndex: String = "wide"): WpmlDroneProfile? {
            val drone = grab(xml, "droneEnumValue") ?: return null
            val payload = grab(xml, "payloadEnumValue") ?: return null
            return WpmlDroneProfile(
                displayName, drone, grab(xml, "droneSubEnumValue") ?: 0, payload,
                grab(xml, "payloadSubEnumValue") ?: 0, grab(xml, "payloadPositionIndex") ?: 0,
                lensIndex, verifiedAgainstFly = true,
            )
        }
    }
}

data class WpmlExportOptions(
    val drone: WpmlDroneProfile,
    val missionName: String = "skyplan",
    val author: String = "SkyPlan",
    val takeOffSecurityHeightM: Double = 20.0,
    val finishAction: FinishAction = FinishAction.GO_HOME,
    val rcLostAction: RcLostAction = RcLostAction.GO_BACK,
    val globalTransitionalSpeedMps: Double = 8.0,
    /** Límite de waypoints por misión en DJI Fly. VERIFÍCALO en tu versión de Fly/firmware. */
    val maxWaypointsPerMission: Int = 99,
    /** Se suma a toda altura relativa (p. ej. si despegas más alto/bajo que el punto planificado). */
    val heightOffsetM: Double = 0.0,
    /** Dispara una foto en el primer waypoint de cada línea además del intervalo por distancia. */
    val photoAtLineStart: Boolean = true,
    val clockMs: () -> Long = System::currentTimeMillis,
)

class WpmlMission(
    val fileName: String,
    val kmz: ByteArray,
    val templateKml: String,
    val waylinesWpml: String,
    val waypointCount: Int,
)
