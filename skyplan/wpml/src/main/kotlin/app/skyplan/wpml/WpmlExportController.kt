package app.skyplan.wpml

import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.*
import app.skyplan.core.planner.FlightPlan
import java.io.Closeable

/** Destino de los .kmz generados (Android: Descargas / compartir; JVM: carpeta). Devuelve una descripción de la ubicación. */
fun interface KmzSink { fun save(mission: WpmlMission): String }

/**
 * Tercer driver: Mavic 3, Air 3S, Mini 5 Pro (sin MSDK). No vuela: genera los KMZ para DJI Fly.
 * `MissionSession` lo detecta por `capabilities.autonomousExecution = false` y termina en estado EXPORTED.
 */
class WpmlExportController(
    private val options: WpmlExportOptions,
    private val sink: KmzSink,
) : IDroneController {
    override val capabilities = DroneCapabilities(DriverKind.WPML_EXPORT, liveTelemetry = false, autonomousExecution = false, liveVideo = false)
    override var missionState: MissionState = MissionState.IDLE
        private set

    /** Resultado de la última exportación: (archivo, ubicación). */
    var lastExport: List<Pair<String, String>> = emptyList()
        private set

    private val eventListeners = ArrayList<MissionEventListener>()

    override fun addTelemetryListener(l: TelemetryListener): Closeable = Closeable { }
    override fun addEventListener(l: MissionEventListener): Closeable { eventListeners += l; return Closeable { eventListeners -= l } }
    override suspend fun connect(): Result<Unit> = Result.success(Unit)
    override suspend fun readPreflightInputs() = PreflightInputs.NOT_APPLICABLE

    override suspend fun upload(plan: FlightPlan): Result<Unit> = runCatching {
        missionState = MissionState.UPLOADING
        val missions = WpmlExporter.export(plan, options)
        missions.forEach { WpmlExporter.validate(it) }
        lastExport = missions.map { it.fileName to sink.save(it) }
        missionState = MissionState.EXPORTED
        eventListeners.toList().forEach { it.onEvent(MissionEvent.StateChanged(MissionState.EXPORTED)) }
    }.onFailure { missionState = MissionState.ERROR }

    private fun unsupported(): Result<Unit> =
        Result.failure(UnsupportedOperationException("Este modelo se opera desde DJI Fly: carga el .kmz exportado en el control remoto"))

    override suspend fun start() = unsupported()
    override suspend fun pause() = unsupported()
    override suspend fun resume() = unsupported()
    override suspend fun stop() = unsupported()
    override suspend fun returnToHome() = unsupported()
    override suspend fun disconnect() = Unit
}
