package app.skyplan.core.drone

import app.skyplan.core.camera.DriverKind
import app.skyplan.core.model.LatLng
import app.skyplan.core.planner.FlightPlan
import java.io.Closeable

/** Instantánea de telemetría normalizada (los tres drivers la producen igual). */
data class Telemetry(
    val timestampMs: Long,
    val position: LatLng?,
    val altitudeM: Double,
    val speedMps: Double,
    val batteryPercent: Int,
    val gnssSatellites: Int,
    val headingDeg: Double,
    val compassOk: Boolean,
    /** Índice del waypoint al que se dirige la aeronave (el plan activo, reindexado desde 0). */
    val targetWaypointIndex: Int,
    val photosTaken: Int,
    val microSdFreeMb: Long,
    val isFlying: Boolean,
    /** Batería del control remoto (-1 = desconocida). */
    val rcBatteryPercent: Int = -1,
)

enum class MissionState {
    IDLE, UPLOADING, READY, RUNNING, PAUSED, RETURNING_HOME, AWAITING_BATTERY_SWAP, COMPLETED,
    /** Solo exportación (DJI Fly): el KMZ está generado, la ejecución es manual. */
    EXPORTED, ERROR,
}

sealed interface MissionEvent {
    data class StateChanged(val state: MissionState) : MissionEvent
    data object MissionFinished : MissionEvent
    data class Failure(val message: String) : MissionEvent
}

fun interface TelemetryListener { fun onTelemetry(t: Telemetry) }
fun interface MissionEventListener { fun onEvent(e: MissionEvent) }

data class DroneCapabilities(
    val driver: DriverKind,
    val liveTelemetry: Boolean,
    /** false => solo exporta archivo para DJI Fly. */
    val autonomousExecution: Boolean,
    val liveVideo: Boolean,
)

/**
 * Contrato común de los tres drivers (MSDK v4, MSDK v5, exportador WPML).
 * Sin dependencias de coroutines: `suspend` es del stdlib y los listeners son callbacks simples.
 */
interface IDroneController {
    val capabilities: DroneCapabilities
    val missionState: MissionState

    fun addTelemetryListener(l: TelemetryListener): Closeable
    fun addEventListener(l: MissionEventListener): Closeable

    suspend fun connect(): Result<Unit>
    /** Hechos medidos por el hardware para el checklist (null = no disponible/no aplica). */
    suspend fun readPreflightInputs(): PreflightInputs
    suspend fun upload(plan: FlightPlan): Result<Unit>
    suspend fun start(): Result<Unit>
    suspend fun pause(): Result<Unit>
    suspend fun resume(): Result<Unit>
    suspend fun stop(): Result<Unit>
    suspend fun returnToHome(): Result<Unit>
    suspend fun disconnect()
}
