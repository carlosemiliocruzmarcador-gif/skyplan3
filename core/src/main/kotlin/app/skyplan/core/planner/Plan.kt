package app.skyplan.core.planner

import app.skyplan.core.camera.CameraProfile
import app.skyplan.core.model.LatLng
import app.skyplan.core.terrain.ElevationProvider

enum class PatternType { GRID_2D, GRID_3D }
enum class PlanKind { AREA, CORRIDOR, ORBIT }
enum class ShotMode {
    /** Waypoints solo en extremos/quiebres/terreno; la aeronave dispara cada N m (trigger por distancia). */
    DISTANCE_INTERVAL,
    /** Un waypoint por foto, con acción takePhoto en cada uno. Más robusto, pero consume waypoints. */
    AT_EVERY_WAYPOINT,
}
enum class WaypointRole { LINE_START, LINE_MID, LINE_END, ORBIT }
enum class SpeedLimit { MOTION_BLUR, MIN_SHOT_INTERVAL, AIRCRAFT_MAX, USER_OVERRIDE }

sealed interface AltitudeSpec {
    /** Altura sobre el terreno (AGL) en metros. */
    data class Agl(val meters: Double) : AltitudeSpec
    /** GSD objetivo en m/px; la altura se deriva del perfil de cámara. */
    data class Gsd(val metersPerPx: Double) : AltitudeSpec {
        companion object { fun cm(cmPerPx: Double) = Gsd(cmPerPx / 100.0) }
    }
}

data class SurveyParams(
    val camera: CameraProfile,
    val altitude: AltitudeSpec,
    val frontOverlap: Double = 0.80,            // along-track
    val sideOverlap: Double = 0.70,             // cross-track
    val pattern: PatternType = PatternType.GRID_2D,
    /** Rumbo de las líneas (0..360). null = óptimo (mínimo nº de líneas/giros). */
    val flightHeadingDeg: Double? = null,
    /** Inclinación del gimbal: -90° = nadir, 0° = horizontal, positivo = hacia arriba. null = -90° en 2D y -75° en 3D. */
    val gimbalPitchDeg: Double? = null,
    val shotMode: ShotMode = ShotMode.DISTANCE_INTERVAL,
    val speedOverrideMps: Double? = null,
    val shutterSpeedSec: Double = 1.0 / 800.0,
    val maxBlurPx: Double = 0.5,
    /** Prolongación de cada línea más allá del polígono. null = 1 intervalo de disparo. */
    val lineExtensionM: Double? = null,
    /** Punto de despegue simulado (aproximación, retorno y altura relativa). */
    val takeoff: LatLng? = null,
    /** Con provider => altura constante sobre el suelo (AGL). Sin él => vuelo a altura plana. */
    val elevation: ElevationProvider? = null,
    val terrainToleranceM: Double = 2.0,
    val terrainSampleStepM: Double = 10.0,
    val legalMaxAglM: Double = 120.0,
    val turnPenaltyS: Double = 4.0,
    val transitSpeedMps: Double? = null,
    /** Minutos útiles por batería (hasta el umbral de RTH). null = no estimar. */
    val batteryUsableMin: Double? = null,
) {
    init {
        require(frontOverlap in 0.05..0.95) { "frontOverlap debe estar en 0.05..0.95" }
        require(sideOverlap in 0.05..0.95) { "sideOverlap debe estar en 0.05..0.95" }
        require(shutterSpeedSec > 0 && maxBlurPx > 0) { "Obturador/blur inválidos" }
        require(terrainSampleStepM >= 1.0) { "terrainSampleStepM >= 1 m" }
        gimbalPitchDeg?.let { require(it in -90.0..60.0) { "El ángulo de cámara debe estar entre -90° (nadir) y +60° (hacia arriba)" } }
    }
}

data class Waypoint(
    val index: Int,
    val position: LatLng,
    val role: WaypointRole,
    val lineIndex: Int,
    val distAlongLineM: Double,
    val groundElevationM: Double?,
    val aglM: Double,
    /** Altura respecto al punto de despegue (lo que consumen WPML y los SDK). */
    val heightAboveTakeoffM: Double,
    val speedMps: Double,
    val headingDeg: Double,
    val gimbalPitchDeg: Double,
    val takePhoto: Boolean,
    /** Distancia entre disparos en el tramo hacia el siguiente waypoint; null = sin disparo. */
    val photoIntervalToNextM: Double?,
)

data class ShotPoint(
    /** Índice GLOBAL (estable aunque se reanude la misión). */
    val index: Int,
    val position: LatLng,
    val heightAboveTakeoffM: Double,
    val lineIndex: Int,
    val distAlongLineM: Double,
    val headingDeg: Double,
)

data class MissionStats(
    val gsdCm: Double,
    val aglM: Double,
    val footprintAcrossM: Double,
    val footprintAlongM: Double,
    val lineSpacingM: Double,
    val shotSpacingM: Double,
    val cruiseSpeedMps: Double,
    val speedLimitedBy: SpeedLimit,
    val lineCount: Int,
    val waypointCount: Int,
    val photoCount: Int,
    val surveyDistanceM: Double,
    val totalDistanceM: Double,
    val durationS: Double,
    val batteriesNeeded: Int?,
)

data class PlanMeta(val turnPenaltyS: Double, val transitSpeedMps: Double, val batteryUsableMin: Double?)

data class FlightPlan(
    val kind: PlanKind,
    val camera: CameraProfile,
    val shotMode: ShotMode,
    val waypoints: List<Waypoint>,
    val shots: List<ShotPoint>,
    val stats: MissionStats,
    val meta: PlanMeta,
    val takeoff: LatLng?,
    val takeoffGroundElevationM: Double?,
    val flightHeadingDeg: Double?,
    val warnings: List<String>,
)
