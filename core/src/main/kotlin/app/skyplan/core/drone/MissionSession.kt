package app.skyplan.core.drone

import app.skyplan.core.planner.FlightPlan
import app.skyplan.core.planner.resumeAfterShot
import java.io.Closeable

data class SessionConfig(
    /** Al llegar a este % de batería: pausa, guarda el punto exacto y ejecuta RTH. */
    val returnBatteryPercent: Int = 30,
    /** Fotos que se repiten al reanudar (0 = justo la siguiente; 1 = solape de seguridad). */
    val resumeOverlapShots: Int = 1,
    val preflight: PreflightConfig = PreflightConfig(),
)

sealed interface StartResult {
    data object Started : StartResult
    data object Exported : StartResult
    data object AlreadyComplete : StartResult
    data class Blocked(val report: PreflightReport) : StartResult
    data class Failed(val message: String) : StartResult
}

/**
 * Orquesta una misión de principio a fin sobre cualquier IDroneController:
 * preflight → subir → ejecutar → (batería crítica → pausar, guardar punto exacto, RTH) → cambio de batería → reanudar.
 * El progreso se persiste en [MissionStore]; [restore] reconstruye la sesión tras reiniciar la app.
 *
 * [launcher] lanza trabajo `suspend` desde los callbacks de telemetría (en la app: `scope.launch { }`;
 * en tests/simulación: `SyncRunner.run`).
 */
class MissionSession(
    val missionId: String,
    val name: String,
    private val originalPlan: FlightPlan,
    private val controller: IDroneController,
    private val store: MissionStore,
    private val launcher: (suspend () -> Unit) -> Unit,
    private val cfg: SessionConfig = SessionConfig(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Closeable {

    var state: MissionState = MissionState.IDLE
        private set
    var onStateChanged: ((MissionState) -> Unit)? = null
    /** Permite a la app añadir hechos que no conoce el dron (p. ej. batería del celular) antes del checklist. */
    var inputsEnricher: (PreflightInputs) -> PreflightInputs = { it }
    var onTelemetry: ((Telemetry) -> Unit)? = null

    private var activePlan = originalPlan
    private var lastShot = -1
    private var lastWaypoint = 0
    private var batteryCycle = 1
    private var returning = false
    private var lastPersistedShot = Int.MIN_VALUE

    private val subs = listOf(
        controller.addTelemetryListener { handleTelemetry(it) },
        controller.addEventListener { handleEvent(it) },
    )

    val progress: MissionProgress get() = snapshot(statusFor(state))
    val currentBatteryCycle: Int get() = batteryCycle
    val lastCapturedShotIndex: Int get() = lastShot

    // ------------------------------------------------------------------ arranque
    suspend fun start(conflictingApps: List<String> = emptyList()): StartResult {
        store.savePlan(missionId, name, originalPlan)
        val inputs = inputsEnricher(controller.readPreflightInputs().let { if (conflictingApps.isEmpty()) it else it.copy(conflictingApps = conflictingApps) })
        val report = Preflight.evaluate(inputs, activePlan, cfg.preflight)
        if (!report.ok) return StartResult.Blocked(report)
        return launch(activePlan)
    }

    /** Tras aterrizar y cambiar la batería: reanuda EXACTAMENTE desde la siguiente foto pendiente. */
    suspend fun resumeAfterBatterySwap(conflictingApps: List<String> = emptyList()): StartResult {
        if (state != MissionState.AWAITING_BATTERY_SWAP) return StartResult.Failed("La misión no está esperando cambio de batería (estado $state)")
        val floor = originalPlan.shots.firstOrNull()?.index?.minus(1) ?: -1
        val from = (lastShot - cfg.resumeOverlapShots).coerceAtLeast(floor)
        val resumed = originalPlan.resumeAfterShot(from)
        if (resumed == null) { finish(); return StartResult.AlreadyComplete }
        val inputs = inputsEnricher(controller.readPreflightInputs().let { if (conflictingApps.isEmpty()) it else it.copy(conflictingApps = conflictingApps) })
        val report = Preflight.evaluate(inputs, resumed, cfg.preflight)
        if (!report.ok) return StartResult.Blocked(report)
        batteryCycle++
        returning = false
        return launch(resumed)
    }

    /** Pausa/aborta a petición del piloto: mismo procedimiento que batería crítica. */
    suspend fun pauseAndReturn() { if (state == MissionState.RUNNING) doPauseAndReturn() }

    private suspend fun launch(plan: FlightPlan): StartResult {
        setState(MissionState.UPLOADING)
        controller.upload(plan).onFailure { return fail(it) }
        if (!controller.capabilities.autonomousExecution) {
            setState(MissionState.EXPORTED); persist(MissionStatus.PLANNED); return StartResult.Exported
        }
        controller.start().onFailure { return fail(it) }
        activePlan = plan
        lastPersistedShot = Int.MIN_VALUE
        setState(MissionState.RUNNING); persist(MissionStatus.RUNNING)
        return StartResult.Started
    }

    // ------------------------------------------------------------------ eventos del dron
    private fun handleTelemetry(t: Telemetry) {
        onTelemetry?.invoke(t)
        when (state) {
            MissionState.RUNNING -> {
                lastWaypoint = t.targetWaypointIndex
                val shot = ShotTracker.lastShotIndex(activePlan, t.targetWaypointIndex, t.position)
                if (shot > lastShot) lastShot = shot
                if (lastShot != lastPersistedShot) { persist(MissionStatus.RUNNING); lastPersistedShot = lastShot }
                if (t.batteryPercent in 0..cfg.returnBatteryPercent && !returning) {
                    returning = true
                    launcher { doPauseAndReturn() }
                }
            }
            MissionState.RETURNING_HOME -> if (!t.isFlying) { setState(MissionState.AWAITING_BATTERY_SWAP); persist(MissionStatus.AWAITING_BATTERY_SWAP) }
            else -> Unit
        }
    }

    private fun handleEvent(e: MissionEvent) {
        when (e) {
            is MissionEvent.MissionFinished -> if (state == MissionState.RUNNING) finish()
            is MissionEvent.Failure -> if (state == MissionState.RUNNING) { setState(MissionState.ERROR); persist(MissionStatus.ABORTED) }
            is MissionEvent.StateChanged -> Unit
        }
    }

    private suspend fun doPauseAndReturn() {
        returning = true
        controller.pause()   // si falla igualmente intentamos el RTH: la seguridad manda
        // Estimación final con la última telemetría conocida
        persist(MissionStatus.AWAITING_BATTERY_SWAP)
        controller.returnToHome().onFailure { fail(it); return }
        setState(MissionState.RETURNING_HOME)
    }

    private fun finish() {
        activePlan.shots.lastOrNull()?.let { lastShot = it.index }
        setState(MissionState.COMPLETED); persist(MissionStatus.COMPLETED)
    }

    private fun fail(t: Throwable): StartResult.Failed {
        setState(MissionState.ERROR); return StartResult.Failed(t.message ?: t.toString())
    }

    // ------------------------------------------------------------------ persistencia
    private fun statusFor(s: MissionState) = when (s) {
        MissionState.RUNNING, MissionState.PAUSED, MissionState.UPLOADING, MissionState.READY -> MissionStatus.RUNNING
        MissionState.RETURNING_HOME, MissionState.AWAITING_BATTERY_SWAP -> MissionStatus.AWAITING_BATTERY_SWAP
        MissionState.COMPLETED -> MissionStatus.COMPLETED
        MissionState.ERROR -> MissionStatus.ABORTED
        else -> MissionStatus.PLANNED
    }

    private fun snapshot(status: MissionStatus) = MissionProgress(missionId, status, lastWaypoint, lastShot, batteryCycle, clock())
    private fun persist(status: MissionStatus) = store.saveProgress(snapshot(status))

    private fun setState(s: MissionState) { if (state != s) { state = s; onStateChanged?.invoke(s) } }

    override fun close() = subs.forEach { it.close() }

    companion object {
        /** Reconstruye una sesión interrumpida (app cerrada, batería cambiada) desde el almacén. */
        fun restore(
            missionId: String, controller: IDroneController, store: MissionStore,
            launcher: (suspend () -> Unit) -> Unit, cfg: SessionConfig = SessionConfig(), clock: () -> Long = System::currentTimeMillis,
        ): MissionSession? {
            val plan = store.loadPlan(missionId) ?: return null
            val p = store.loadProgress(missionId) ?: return null
            val name = store.list().firstOrNull { it.missionId == missionId }?.name ?: missionId
            return MissionSession(missionId, name, plan, controller, store, launcher, cfg, clock).also {
                it.lastShot = p.lastShotIndex; it.lastWaypoint = p.lastWaypointIndex; it.batteryCycle = p.batteryCycle
                it.state = when (p.status) {
                    MissionStatus.AWAITING_BATTERY_SWAP, MissionStatus.RUNNING -> MissionState.AWAITING_BATTERY_SWAP
                    MissionStatus.COMPLETED -> MissionState.COMPLETED
                    else -> MissionState.IDLE
                }
            }
        }
    }
}
