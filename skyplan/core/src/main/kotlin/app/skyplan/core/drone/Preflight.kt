package app.skyplan.core.drone

import app.skyplan.core.planner.FlightPlan

/** Hechos medidos por la aeronave. null = no disponible (p. ej. modo exportación). */
data class PreflightInputs(
    val compassOk: Boolean?,
    val gnssSatellites: Int?,
    val microSdFreeMb: Long?,
    val batteryPercent: Int?,
    val gpsModeActive: Boolean? = null,
    /** Batería del control remoto y del celular (null = no disponible). */
    val rcBatteryPercent: Int? = null,
    val phoneBatteryPercent: Int? = null,
    val phoneCharging: Boolean = false,
    /** Apps DJI detectadas en primer plano / instaladas que pueden pelear por el USB. */
    val conflictingApps: List<String> = emptyList(),
) {
    companion object { val NOT_APPLICABLE = PreflightInputs(null, null, null, null) }
}

data class PreflightConfig(
    /** "más de 10 satélites": se exige estrictamente mayor. */
    val minSatellites: Int = 10,
    val minStartBatteryPercent: Int = 80,
    val minRcBatteryPercent: Int = 30,
    val minPhoneBatteryPercent: Int = 25,
    val mbPerMegapixel: Double = 0.45,        // JPEG de DJI ≈ 0.35–0.55 MB/MP
    val sdSafetyFactor: Double = 1.25,
)

data class PreflightCheck(val name: String, val passed: Boolean, val detail: String, val blocking: Boolean = true)

data class PreflightReport(val checks: List<PreflightCheck>) {
    val ok: Boolean get() = checks.none { it.blocking && !it.passed }
    val failed: List<PreflightCheck> get() = checks.filter { !it.passed }
}

object Preflight {
    fun evaluate(i: PreflightInputs, plan: FlightPlan, cfg: PreflightConfig = PreflightConfig()): PreflightReport {
        val checks = ArrayList<PreflightCheck>()
        fun na(name: String) = PreflightCheck(name, true, "No verificable en este modo", blocking = false)

        checks += i.conflictingApps.let { apps ->
            if (apps.isEmpty()) PreflightCheck("Apps DJI en conflicto", true, "Ninguna detectada")
            else PreflightCheck("Apps DJI en conflicto", false, "Cierra: ${apps.joinToString()}")
        }
        checks += i.compassOk?.let { PreflightCheck("Brújula", it, if (it) "OK" else "Error de brújula: calibra") } ?: na("Brújula")
        checks += i.gnssSatellites?.let {
            PreflightCheck("GNSS", it > cfg.minSatellites, "$it satélites (se exigen > ${cfg.minSatellites})")
        } ?: na("GNSS")
        checks += i.microSdFreeMb?.let { free ->
            val photoMb = plan.camera.megapixels * cfg.mbPerMegapixel
            val need = plan.shots.size * photoMb * cfg.sdSafetyFactor
            PreflightCheck("Espacio microSD", free >= need, "Libre %d MB, necesario ≈ %d MB (%d fotos)"
                .format(free, need.toLong(), plan.shots.size))
        } ?: na("Espacio microSD")
        checks += i.batteryPercent?.let {
            PreflightCheck("Batería", it >= cfg.minStartBatteryPercent, "$it % (mínimo ${cfg.minStartBatteryPercent} %)")
        } ?: na("Batería")
        checks += i.rcBatteryPercent?.takeIf { it >= 0 }?.let {
            PreflightCheck("Batería del mando", it >= cfg.minRcBatteryPercent, "$it % (mínimo ${cfg.minRcBatteryPercent} %)")
        } ?: na("Batería del mando")
        checks += i.phoneBatteryPercent?.takeIf { it >= 0 }?.let {
            PreflightCheck("Batería del celular", it >= cfg.minPhoneBatteryPercent || i.phoneCharging,
                "$it %${if (i.phoneCharging) " (cargando)" else ""} (mínimo ${cfg.minPhoneBatteryPercent} %)")
        } ?: na("Batería del celular")
        checks += i.gpsModeActive?.let { PreflightCheck("Modo GPS", it, if (it) "OK" else "Sin modo GPS/ATTI") } ?: na("Modo GPS")
        checks += PreflightCheck("Aviso del plan", plan.warnings.isEmpty(),
            if (plan.warnings.isEmpty()) "Sin avisos" else plan.warnings.joinToString(" | "), blocking = false)
        return PreflightReport(checks)
    }
}
