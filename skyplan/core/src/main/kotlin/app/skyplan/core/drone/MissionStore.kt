package app.skyplan.core.drone

import app.skyplan.core.planner.FlightPlan

enum class MissionStatus { PLANNED, RUNNING, AWAITING_BATTERY_SWAP, COMPLETED, ABORTED }

/** Progreso persistente: lo único que hace falta para reanudar aunque la app se reinicie. */
data class MissionProgress(
    val missionId: String,
    val status: MissionStatus,
    val lastWaypointIndex: Int,
    /** Índice GLOBAL de la última foto capturada (-1 = ninguna). */
    val lastShotIndex: Int,
    val batteryCycle: Int,
    val updatedMs: Long,
)

data class MissionSummary(val missionId: String, val name: String, val status: MissionStatus, val updatedMs: Long)

interface MissionStore {
    fun savePlan(missionId: String, name: String, plan: FlightPlan)
    fun loadPlan(missionId: String): FlightPlan?
    fun saveProgress(p: MissionProgress)
    fun loadProgress(missionId: String): MissionProgress?
    fun list(): List<MissionSummary>
    fun delete(missionId: String)
}

/** Implementación en memoria; pasa el plan por PlanCodec para ejercitar la misma ruta que SQLite. */
class InMemoryMissionStore : MissionStore {
    private val plans = LinkedHashMap<String, Pair<String, String>>()
    private val progress = HashMap<String, MissionProgress>()
    override fun savePlan(missionId: String, name: String, plan: FlightPlan) { plans[missionId] = name to PlanCodec.encode(plan) }
    override fun loadPlan(missionId: String) = plans[missionId]?.let { PlanCodec.decode(it.second) }
    override fun saveProgress(p: MissionProgress) { progress[p.missionId] = p }
    override fun loadProgress(missionId: String) = progress[missionId]
    override fun list() = plans.map { (id, v) ->
        MissionSummary(id, v.first, progress[id]?.status ?: MissionStatus.PLANNED, progress[id]?.updatedMs ?: 0L)
    }
    override fun delete(missionId: String) { plans.remove(missionId); progress.remove(missionId) }
}
