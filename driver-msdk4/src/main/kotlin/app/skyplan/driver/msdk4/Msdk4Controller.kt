package app.skyplan.driver.msdk4

// ⚠️ Ver nota en Msdk4Registrar: escrito contra la API v4 documentada, sin compilar con el SDK real.

import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.*
import app.skyplan.core.model.LatLng
import app.skyplan.core.planner.FlightPlan
import app.skyplan.core.planner.WaypointChunker
import dji.common.error.DJIError
import dji.common.camera.SettingsDefinitions
import dji.common.mission.waypoint.WaypointMissionExecutionEvent
import dji.common.mission.waypoint.WaypointMissionState
import dji.common.mission.waypoint.WaypointMissionDownloadEvent
import dji.common.mission.waypoint.WaypointMissionUploadEvent
import dji.sdk.mission.waypoint.WaypointMissionOperator
import dji.sdk.mission.waypoint.WaypointMissionOperatorListener
import dji.sdk.products.Aircraft
import dji.sdk.sdkmanager.DJISDKManager
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Driver MSDK v4 (Mavic 2 Enterprise, Air 2S). Troza el plan en misiones de ≤ 99 waypoints y las encadena:
 * al terminar un tramo sube y arranca el siguiente. La telemetría se publica con el índice del plan COMPLETO.
 */
class Msdk4Controller : IDroneController {
    override val capabilities = DroneCapabilities(DriverKind.MSDK_V4, liveTelemetry = true, autonomousExecution = true, liveVideo = true)
    override var missionState: MissionState = MissionState.IDLE
        private set

    private val telemetryListeners = CopyOnWriteArrayList<TelemetryListener>()
    private val eventListeners = CopyOnWriteArrayList<MissionEventListener>()
    private var aircraft: Aircraft? = null

    // Estado de telemetría (actualizado desde callbacks del SDK)
    @Volatile private var pos: LatLng? = null
    @Volatile private var alt = 0.0
    @Volatile private var speed = 0.0
    @Volatile private var heading = 0.0
    @Volatile private var sats = 0
    @Volatile private var battery = -1
    @Volatile private var compassOk = true
    @Volatile private var flying = false
    @Volatile private var sdFreeMb = -1L
    @Volatile private var targetIndex = 0
    @Volatile private var rcBattery = -1
    @Volatile private var lastStateMs = 0L
    @Volatile private var photoCommands = 0
    /** true = el modelo no admite waypoints nativos (Air 2S, Air 2, Mini…): se vuela por virtual stick. */
    private var useVirtualStick = false
    private var vs: Msdk4VirtualStick? = null
    private val timer = Executors.newSingleThreadScheduledExecutor()

    private var plan: FlightPlan? = null
    private var chunks: List<List<app.skyplan.core.planner.Waypoint>> = emptyList()
    private var offsets: IntArray = IntArray(0)
    private var chunkIdx = 0

    private val operator: WaypointMissionOperator get() = DJISDKManager.getInstance().missionControl.waypointMissionOperator

    override fun addTelemetryListener(l: TelemetryListener): Closeable { telemetryListeners += l; return Closeable { telemetryListeners -= l } }
    override fun addEventListener(l: MissionEventListener): Closeable { eventListeners += l; return Closeable { eventListeners -= l } }

    // ------------------------------------------------------------------ conexión y telemetría
    override suspend fun connect(): Result<Unit> {
        val a = DJISDKManager.getInstance().product as? Aircraft ?: return Result.failure(IllegalStateException("Aeronave no conectada (¿control encendido y cable USB?)"))
        aircraft = a
        useVirtualStick = a.model?.name in VIRTUAL_STICK_MODELS
        a.flightController?.let { fc ->
            fc.setStateCallback { s ->
                val loc = s.aircraftLocation
                if (loc != null && !loc.latitude.isNaN() && !loc.longitude.isNaN()) pos = LatLng(loc.latitude, loc.longitude)
                alt = (loc?.altitude ?: 0f).toDouble()
                sats = s.satelliteCount
                flying = s.isFlying
                speed = Math.hypot(s.velocityX.toDouble(), s.velocityY.toDouble())
                heading = (s.attitude.yaw + 360.0) % 360.0
                lastStateMs = System.currentTimeMillis()
                publish()
            }
            fc.compass?.let { compassOk = !it.hasError() }
        }
        a.battery?.setStateCallback { b -> battery = b.chargeRemainingInPercent }
        a.remoteController?.setChargeRemainingCallback { c -> rcBattery = c.remainingChargeInPercent }   // batería del mando
        a.camera?.setStorageStateCallBack { st -> if (st.storageLocation == SettingsDefinitions.StorageLocation.SDCARD) sdFreeMb = st.remainingSpaceInMB.toLong() }
        operator.addListener(missionListener)
        return Result.success(Unit)
    }

    override suspend fun readPreflightInputs() = PreflightInputs(
        compassOk = compassOk, gnssSatellites = sats, microSdFreeMb = sdFreeMb.takeIf { it >= 0 },
        batteryPercent = battery.takeIf { it >= 0 }, rcBatteryPercent = rcBattery.takeIf { it >= 0 },
    )

    private fun publish() {
        val t = Telemetry(System.currentTimeMillis(), pos, alt, speed, battery, sats, heading, compassOk, targetIndex, if (useVirtualStick) photoCommands else -1, sdFreeMb, flying, rcBattery)
        telemetryListeners.forEach { it.onTelemetry(t) }
    }

    // ------------------------------------------------------------------ misión
    override suspend fun upload(plan: FlightPlan): Result<Unit> {
        this.plan = plan
        if (useVirtualStick) { chunks = emptyList(); targetIndex = 0; photoCommands = 0; setState(MissionState.READY); return Result.success(Unit) }
        chunks = WaypointChunker.split(plan.waypoints, Msdk4MissionMapper.MAX_WAYPOINTS)
        offsets = IntArray(chunks.size).also { var acc = 0; chunks.forEachIndexed { i, c -> it[i] = acc; acc += c.size } }
        chunkIdx = 0; targetIndex = 0
        setState(MissionState.UPLOADING)
        return uploadChunk(0).onSuccess { setState(MissionState.READY) }.onFailure { setState(MissionState.ERROR) }
    }

    private suspend fun uploadChunk(i: Int): Result<Unit> {
        val mission = try { Msdk4MissionMapper.build(chunks[i], lastChunk = i == chunks.lastIndex) } catch (e: Exception) { return Result.failure(e) }
        operator.loadMission(mission)?.let { return Result.failure(IllegalStateException("loadMission: ${it.description}")) }
        return suspendCoroutine { cont -> operator.uploadMission { err -> cont.resume(err.toResult()) } }
    }

    override suspend fun start(): Result<Unit> {
        prepareFlight().onFailure { return Result.failure(it) }
        if (useVirtualStick) return startVirtualStick()
        return startNative()
    }

    private suspend fun sleep(ms: Long) = suspendCoroutine<Unit> { c -> timer.schedule({ c.resume(Unit) }, ms, TimeUnit.MILLISECONDS) }

    /**
     * Antes de empezar: altura de regreso (RTH) por encima de todo el plan y, si el dron está en tierra, despegue automático
     * (el piloto ya lo confirmó en pantalla). Solo continúa cuando el dron está en el aire a ≥ 1 m.
     */
    private suspend fun prepareFlight(): Result<Unit> {
        val fc = aircraft?.flightController ?: return Result.failure(IllegalStateException("Sin controlador de vuelo"))
        val p = plan ?: return Result.failure(IllegalStateException("Sin misión cargada"))
        val rth = (ceil(p.waypoints.maxOf { it.heightAboveTakeoffM }) + 15.0).toInt().coerceIn(30, 500)
        val rthErr = suspendCoroutine<DJIError?> { c -> fc.setGoHomeHeightInMeters(rth) { err -> c.resume(err) } }
        if (rthErr != null) return Result.failure(IllegalStateException("No se pudo fijar la altura de regreso a $rth m: ${rthErr.description}"))
        if (flying) return Result.success(Unit)
        val takeoffErr = suspendCoroutine<DJIError?> { c -> fc.startTakeoff { err -> c.resume(err) } }
        if (takeoffErr != null) return Result.failure(IllegalStateException("Despegue: ${takeoffErr.description}"))
        repeat(60) {                              // hasta 30 s
            if (flying && alt >= 1.0) return Result.success(Unit)
            sleep(500)
        }
        return Result.failure(IllegalStateException("El dron no llegó a despegar en 30 s"))
    }

    private suspend fun startNative(): Result<Unit> = suspendCoroutine { cont ->
        operator.startMission { err -> if (err == null) setState(MissionState.RUNNING); cont.resume(err.toResult()) }
    }
    override suspend fun pause(): Result<Unit> {
        if (useVirtualStick) { vs?.pausePilot(); setState(MissionState.PAUSED); return Result.success(Unit) }
        return pauseNative()
    }

    private suspend fun pauseNative(): Result<Unit> = suspendCoroutine { cont ->
        operator.pauseMission { err -> if (err == null) setState(MissionState.PAUSED); cont.resume(err.toResult()) }
    }
    override suspend fun resume(): Result<Unit> {
        if (useVirtualStick) { vs?.resumePilot(); setState(MissionState.RUNNING); return Result.success(Unit) }
        return resumeNative()
    }

    private suspend fun resumeNative(): Result<Unit> = suspendCoroutine { cont ->
        operator.resumeMission { err -> if (err == null) setState(MissionState.RUNNING); cont.resume(err.toResult()) }
    }
    override suspend fun stop(): Result<Unit> {
        if (useVirtualStick) { vs?.shutdown(); return Result.success(Unit) }
        return suspendCoroutine { cont -> operator.stopMission { err -> cont.resume(err.toResult()) } }
    }

    override suspend fun returnToHome(): Result<Unit> {
        if (useVirtualStick) vs?.shutdown()
        else if (operator.currentState == WaypointMissionState.EXECUTING || operator.currentState == WaypointMissionState.EXECUTION_PAUSED) stop()
        val fc = aircraft?.flightController ?: return Result.failure(IllegalStateException("Sin controlador de vuelo"))
        return suspendCoroutine { cont -> fc.startGoHome { err -> if (err == null) setState(MissionState.RETURNING_HOME); cont.resume(err.toResult()) } }
    }

    override suspend fun disconnect() {
        vs?.release()
        runCatching { operator.removeListener(missionListener) }
        aircraft?.flightController?.setStateCallback(null)
        aircraft?.battery?.setStateCallback(null)
    }

    // ------------------------------------------------------------------ virtual stick (Air 2S y similares)
    private suspend fun startVirtualStick(): Result<Unit> {
        val p = plan ?: return Result.failure(IllegalStateException("Sin misión cargada"))
        val a = aircraft ?: return Result.failure(IllegalStateException("Aeronave no conectada"))
        val fc = a.flightController ?: return Result.failure(IllegalStateException("Sin controlador de vuelo"))
        photoCommands = 0; targetIndex = 0
        val runner = Msdk4VirtualStick(fc, a.camera, a.gimbal, p, {
            val pos = pos; if (pos == null) null else app.skyplan.core.drone.PilotInput(lastStateMs, pos, alt, heading)
        }, object : Msdk4VirtualStick.Listener {
            override fun onTarget(index: Int) { targetIndex = index }
            override fun onPhotoCommanded() { photoCommands++ }
            override fun onFinished() {
                // Al terminar el plan: regreso automático, igual que finishedAction = GO_HOME en la misión nativa
                aircraft?.flightController?.startGoHome { }
                fireEvent(MissionEvent.MissionFinished)
            }
            override fun onError(message: String) {
                aircraft?.flightController?.startGoHome { }      // ante un fallo, lo seguro es volver
                fireEvent(MissionEvent.Failure(message))
            }
        })
        vs = runner
        return runner.start().onSuccess { setState(MissionState.RUNNING) }.onFailure { vs = null }
    }

    // ------------------------------------------------------------------ eventos del operador
    private val missionListener = object : WaypointMissionOperatorListener {
        override fun onDownloadUpdate(e: WaypointMissionDownloadEvent) = Unit
        override fun onUploadUpdate(e: WaypointMissionUploadEvent) = Unit
        override fun onExecutionStart() = Unit
        override fun onExecutionUpdate(e: WaypointMissionExecutionEvent) {
            val p = e.progress ?: return
            targetIndex = offsets.getOrElse(chunkIdx) { 0 } + p.targetWaypointIndex
        }
        override fun onExecutionFinish(error: DJIError?) {
            if (error != null) { fireEvent(MissionEvent.Failure(error.description)); return }
            if (chunkIdx < chunks.lastIndex) {
                chunkIdx++
                Async.launch({ fireEvent(MissionEvent.Failure(it.message ?: "Error encadenando tramo")) }) {
                    uploadChunk(chunkIdx).getOrThrow(); start().getOrThrow()
                }
            } else fireEvent(MissionEvent.MissionFinished)
        }
    }

    private fun fireEvent(e: MissionEvent) = eventListeners.forEach { it.onEvent(e) }
    private fun setState(s: MissionState) { if (missionState != s) { missionState = s; fireEvent(MissionEvent.StateChanged(s)) } }
    private fun DJIError?.toResult(): Result<Unit> = if (this == null) Result.success(Unit) else Result.failure(IllegalStateException(description))

    private companion object {
        /** Modelos (nombres del enum Model del SDK v4) sin misión de waypoints nativa fiable: vuelan por virtual stick. */
        val VIRTUAL_STICK_MODELS = setOf("DJI_AIR_2S", "MAVIC_AIR_2", "DJI_MINI_2", "MAVIC_MINI", "DJI_MINI_SE", "SPARK")
    }
}
