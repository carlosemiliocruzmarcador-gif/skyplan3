package app.skyplan.driver.msdk5

// ⚠️ Ver nota en Msdk5Registrar. Las claves de telemetría (FlightControllerKey/BatteryKey) y WaypointMissionManager
// siguen la API v5 documentada; verifica nombres exactos contra el sample oficial de tu versión.

import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.*
import app.skyplan.core.model.LatLng
import app.skyplan.core.planner.FlightPlan
import app.skyplan.wpml.WpmlExportOptions
import app.skyplan.wpml.WpmlExporter
import dji.sdk.keyvalue.key.BatteryKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.RemoteControllerKey
import dji.sdk.keyvalue.value.common.EmptyMsg
import dji.sdk.keyvalue.value.common.LocationCoordinate3D
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.manager.aircraft.waypoint3.WaypointMissionManager
import dji.v5.manager.aircraft.waypoint3.model.WaylineExecutingInfo
import dji.v5.manager.aircraft.waypoint3.model.WaypointMissionExecuteState
import dji.v5.manager.aircraft.waypoint3.WaylineExecutingInfoListener
import dji.v5.manager.aircraft.waypoint3.WaypointMissionExecuteStateListener
import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Driver MSDK v5 (Mini 4 Pro con RC-N2, Mavic 3 Enterprise). Ejecuta el MISMO KMZ que genera :wpml
 * (WpmlExporter) mediante WaypointMissionManager: un único motor de misión para v5 y para DJI Fly.
 */
class Msdk5Controller(
    private val options: WpmlExportOptions,
    private val workDir: File,
) : IDroneController {
    override val capabilities = DroneCapabilities(DriverKind.MSDK_V5, liveTelemetry = true, autonomousExecution = true, liveVideo = true)
    override var missionState: MissionState = MissionState.IDLE
        private set

    private val telemetryListeners = CopyOnWriteArrayList<TelemetryListener>()
    private val eventListeners = CopyOnWriteArrayList<MissionEventListener>()
    private val holder = Any()
    private val mgr get() = WaypointMissionManager.getInstance()

    @Volatile private var pos: LatLng? = null
    @Volatile private var alt = 0.0
    @Volatile private var speed = 0.0
    @Volatile private var heading = 0.0
    @Volatile private var sats = 0
    @Volatile private var battery = -1
    @Volatile private var compassOk = true
    @Volatile private var flying = false
    @Volatile private var targetIndex = 0
    @Volatile private var rcBattery = -1
    private var missionName: String? = null

    override fun addTelemetryListener(l: TelemetryListener): Closeable { telemetryListeners += l; return Closeable { telemetryListeners -= l } }
    override fun addEventListener(l: MissionEventListener): Closeable { eventListeners += l; return Closeable { eventListeners -= l } }

    override suspend fun connect(): Result<Unit> {
        val km = KeyManager.getInstance()
        km.listen(KeyTools.createKey(FlightControllerKey.KeyAircraftLocation3D), holder) { _, v: LocationCoordinate3D? ->
            if (v != null && !v.latitude.isNaN() && !v.longitude.isNaN()) { pos = LatLng(v.latitude, v.longitude); alt = v.altitude }
            publish()
        }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyGPSSatelliteCount), holder) { _, v: Int? -> sats = v ?: 0 }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyCompassHasError), holder) { _, v: Boolean? -> compassOk = v != true }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyIsFlying), holder) { _, v: Boolean? -> flying = v == true }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyAircraftVelocity), holder) { _, v ->
            if (v != null) speed = Math.hypot(v.x, v.y)
        }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyAircraftAttitude), holder) { _, v ->
            if (v != null) heading = (v.yaw + 360.0) % 360.0
        }
        km.listen(KeyTools.createKey(BatteryKey.KeyChargeRemainingInPercent), holder) { _, v: Int? -> battery = v ?: -1 }
        // Batería del mando (RemoteControllerKey.KeyBatteryInfo): el nombre del campo puede variar entre versiones
        km.listen(KeyTools.createKey(RemoteControllerKey.KeyBatteryInfo), holder) { _, v -> rcBattery = v?.batteryPercent ?: -1 }

        mgr.addWaylineExecutingInfoListener(object : WaylineExecutingInfoListener {
            override fun onWaylineUpdate(info: WaylineExecutingInfo) { targetIndex = info.currentWaypointIndex }
        })
        mgr.addWaypointMissionExecuteStateListener(WaypointMissionExecuteStateListener { state: WaypointMissionExecuteState ->
            // Se compara por nombre para tolerar cambios de enum entre versiones menores del SDK
            val n = state.name.uppercase()
            when {
                n.contains("FINISH") -> fire(MissionEvent.MissionFinished)
                n.contains("EXECUTING") -> setState(MissionState.RUNNING)
                n.contains("PAUSE") || n.contains("INTERRUPT") -> setState(MissionState.PAUSED)
            }
        })
        return Result.success(Unit)
    }

    // El SDK v5 expone almacenamiento por CameraKey.KeyCameraStorageInfos; su estructura varía por modelo.
    // Hasta validarla con tu dron, se reporta "desconocido" y el checklist lo marca como no verificable.
    override suspend fun readPreflightInputs() = PreflightInputs(
        compassOk = compassOk, gnssSatellites = sats, microSdFreeMb = null, batteryPercent = battery.takeIf { it >= 0 }, rcBatteryPercent = rcBattery.takeIf { it >= 0 },
    )

    private fun publish() {
        val t = Telemetry(System.currentTimeMillis(), pos, alt, speed, battery, sats, heading, compassOk, targetIndex, -1, -1L, flying, rcBattery)
        telemetryListeners.forEach { it.onTelemetry(t) }
    }

    override suspend fun upload(plan: FlightPlan): Result<Unit> {
        setState(MissionState.UPLOADING)
        val parts = WpmlExporter.export(plan, options.copy(maxWaypointsPerMission = 2000))
        if (parts.size > 1) { setState(MissionState.ERROR); return Result.failure(IllegalStateException("El plan excede un KMZ (${parts.size} partes): divide el área")) }
        val m = parts.single()
        workDir.mkdirs()
        val file = File(workDir, m.fileName).also { it.writeBytes(m.kmz) }
        missionName = file.nameWithoutExtension
        return suspendCoroutine { cont ->
            mgr.pushKMZFileToAircraft(file.absolutePath, object : CommonCallbacks.CompletionCallbackWithProgress<Double> {
                override fun onProgressUpdate(p: Double) = Unit
                override fun onSuccess() { setState(MissionState.READY); cont.resume(Result.success(Unit)) }
                override fun onFailure(error: IDJIError) { setState(MissionState.ERROR); cont.resume(Result.failure(IllegalStateException(error.description()))) }
            })
        }
    }

    override suspend fun start(): Result<Unit> {
        val name = missionName ?: return Result.failure(IllegalStateException("Sin misión cargada"))
        return completion { cb -> mgr.startMission(name, listOf(0), cb) }.onSuccess { setState(MissionState.RUNNING) }
    }
    override suspend fun pause() = completion { cb -> mgr.pauseMission(cb) }.onSuccess { setState(MissionState.PAUSED) }
    override suspend fun resume() = completion { cb -> mgr.resumeMission(cb) }.onSuccess { setState(MissionState.RUNNING) }
    override suspend fun stop(): Result<Unit> { val n = missionName ?: return Result.success(Unit); return completion { cb -> mgr.stopMission(n, cb) } }

    override suspend fun returnToHome(): Result<Unit> {
        runCatching { stop() }
        return suspendCoroutine { cont ->
            KeyManager.getInstance().performAction(KeyTools.createKey(FlightControllerKey.KeyStartGoHome), EmptyMsg(),
                object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                    override fun onSuccess(r: EmptyMsg?) { setState(MissionState.RETURNING_HOME); cont.resume(Result.success(Unit)) }
                    override fun onFailure(error: IDJIError) { cont.resume(Result.failure(IllegalStateException(error.description()))) }
                })
        }
    }

    override suspend fun disconnect() { KeyManager.getInstance().cancelListen(holder) }

    private suspend fun completion(call: (CommonCallbacks.CompletionCallback) -> Unit): Result<Unit> = suspendCoroutine { cont ->
        call(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() = cont.resume(Result.success(Unit))
            override fun onFailure(error: IDJIError) = cont.resume(Result.failure(IllegalStateException(error.description())))
        })
    }

    private fun fire(e: MissionEvent) = eventListeners.forEach { it.onEvent(e) }
    private fun setState(s: MissionState) { if (missionState != s) { missionState = s; fire(MissionEvent.StateChanged(s)) } }
}
