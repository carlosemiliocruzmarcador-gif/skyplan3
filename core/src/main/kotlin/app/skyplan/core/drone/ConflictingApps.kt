package app.skyplan.core.drone

/**
 * Política pura para detectar apps DJI que compiten por el USB del control. La obtención de datos es de la
 * plataforma (PackageManager / UsageStatsManager); aquí solo se decide.
 */
object ConflictingApps {
    val DJI_PACKAGES: Map<String, String> = mapOf(
        "dji.go.v5" to "DJI Fly",
        "dji.go.v4" to "DJI GO 4",
        "dji.pilot2" to "DJI Pilot 2",
        "dji.pilot" to "DJI Pilot",
    )

    data class Report(val conflicts: List<String>, val installed: List<String>, val verified: Boolean)

    /** [recentForeground] = null cuando la plataforma no permite saberlo (sin permiso de uso de apps). */
    fun evaluate(installedPackages: Set<String>, recentForeground: Set<String>?): Report {
        val installed = DJI_PACKAGES.filterKeys { it in installedPackages }.values.toList()
        val conflicts = recentForeground?.let { fg -> DJI_PACKAGES.filterKeys { it in fg }.values.toList() } ?: emptyList()
        return Report(conflicts, installed, verified = recentForeground != null)
    }
}
