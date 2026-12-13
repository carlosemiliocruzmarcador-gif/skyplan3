package app.skyplan.platform

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import app.skyplan.core.drone.ConflictingApps

/**
 * Detecta apps DJI que compiten por el USB del control. Android NO permite ver procesos de otras apps, así que:
 *  - instaladas: PackageManager (requiere <queries> en el manifest, Android 11+)
 *  - en primer plano: UsageStatsManager, solo si el usuario concede "Acceso a datos de uso" a SkyPlan.
 * Sin ese permiso el resultado se marca `verified = false` y la UI pide cerrar la app DJI manualmente.
 */
object AndroidConflictChecker {
    fun check(context: Context): ConflictingApps.Report {
        val pm = context.packageManager
        val installed = ConflictingApps.DJI_PACKAGES.keys.filter { pkg ->
            try { pm.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
        }.toSet()
        return ConflictingApps.evaluate(installed, if (hasUsageAccess(context)) foregroundPackages(context) else null)
    }

    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }

    private fun foregroundPackages(context: Context): Set<String> {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 15 * 60_000L, now)
        val fg = HashSet<String>()
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            @Suppress("DEPRECATION")
            when (e.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> fg += e.packageName
                UsageEvents.Event.MOVE_TO_BACKGROUND -> fg -= e.packageName
            }
        }
        return fg
    }

    fun usageAccessIntent() = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    fun appInfoIntent(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
}
