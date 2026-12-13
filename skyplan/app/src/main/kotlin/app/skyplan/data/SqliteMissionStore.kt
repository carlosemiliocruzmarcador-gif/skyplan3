package app.skyplan.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.skyplan.core.drone.*
import app.skyplan.core.planner.FlightPlan

/**
 * Persistencia SQLite (framework, sin Room): el plan completo como texto (PlanCodec) + el progreso exacto.
 * Se escribe en cada foto nueva estimada => tras un cierre brusco o cambio de batería se reanuda en el punto exacto.
 */
class SqliteMissionStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "skyplan.db", null, 1), MissionStore {

    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true); db.enableWriteAheadLogging() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE missions(id TEXT PRIMARY KEY, name TEXT NOT NULL, plan TEXT NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE progress(mission_id TEXT PRIMARY KEY REFERENCES missions(id) ON DELETE CASCADE,
            status TEXT NOT NULL, last_wp INTEGER NOT NULL, last_shot INTEGER NOT NULL, battery_cycle INTEGER NOT NULL, updated INTEGER NOT NULL)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized override fun savePlan(missionId: String, name: String, plan: FlightPlan) {
        val v = ContentValues().apply {
            put("id", missionId); put("name", name); put("plan", PlanCodec.encode(plan)); put("created", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("missions", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized override fun loadPlan(missionId: String): FlightPlan? =
        readableDatabase.rawQuery("SELECT plan FROM missions WHERE id=?", arrayOf(missionId)).use { c ->
            if (c.moveToFirst()) PlanCodec.decode(c.getString(0)) else null
        }

    @Synchronized override fun saveProgress(p: MissionProgress) {
        val v = ContentValues().apply {
            put("mission_id", p.missionId); put("status", p.status.name); put("last_wp", p.lastWaypointIndex)
            put("last_shot", p.lastShotIndex); put("battery_cycle", p.batteryCycle); put("updated", p.updatedMs)
        }
        writableDatabase.insertWithOnConflict("progress", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized override fun loadProgress(missionId: String): MissionProgress? =
        readableDatabase.rawQuery("SELECT status,last_wp,last_shot,battery_cycle,updated FROM progress WHERE mission_id=?", arrayOf(missionId)).use { c ->
            if (!c.moveToFirst()) null
            else MissionProgress(missionId, MissionStatus.valueOf(c.getString(0)), c.getInt(1), c.getInt(2), c.getInt(3), c.getLong(4))
        }

    @Synchronized override fun list(): List<MissionSummary> =
        readableDatabase.rawQuery(
            "SELECT m.id, m.name, COALESCE(p.status,'PLANNED'), COALESCE(p.updated, m.created) FROM missions m LEFT JOIN progress p ON p.mission_id=m.id ORDER BY 4 DESC", null
        ).use { c ->
            val out = ArrayList<MissionSummary>()
            while (c.moveToNext()) out += MissionSummary(c.getString(0), c.getString(1), MissionStatus.valueOf(c.getString(2)), c.getLong(3))
            out
        }

    @Synchronized override fun delete(missionId: String) {
        writableDatabase.delete("missions", "id=?", arrayOf(missionId))   // progress cae por ON DELETE CASCADE
    }
}
