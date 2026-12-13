package app.skyplan

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.skyplan.core.camera.DriverKind
import app.skyplan.core.camera.DroneModel
import app.skyplan.core.camera.CameraProfile
import app.skyplan.core.drone.IDroneController
import app.skyplan.core.drone.MissionSession
import app.skyplan.core.drone.MissionStore
import app.skyplan.core.drone.SimulatedDroneController
import app.skyplan.core.planner.FlightPlan
import app.skyplan.data.SqliteMissionStore
import app.skyplan.platform.AndroidKmzSink
import app.skyplan.wpml.WpmlDroneProfile
import app.skyplan.wpml.WpmlExportController
import app.skyplan.wpml.WpmlExportOptions
import java.io.File

/** Contenedor de dependencias y estado compartido entre pantallas (sin framework de DI). */
object AppGraph {
    lateinit var appContext: Context
        private set
    private val main = Handler(Looper.getMainLooper())

    fun init(c: Context) { appContext = c.applicationContext }
    fun ui(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }

    val store: MissionStore by lazy { SqliteMissionStore(appContext) }

    var model: DroneModel = DroneModel.MAVIC_3
    var camera: CameraProfile? = null
    var plan: FlightPlan? = null
    var controller: IDroneController? = null
    var session: MissionSession? = null
    var simulation: SimulatedDroneController? = null
    var restoreMissionId: String? = null
    /** Compensación de altura respecto al punto de despegue (m); se aplica al exportar el KMZ. */
    var heightOffsetM: Double = 0.0

    // ---- perfil WPML por modelo (valores reales leídos de un KMZ exportado por DJI Fly)
    private val prefs get() = appContext.getSharedPreferences("wpml_profiles", Context.MODE_PRIVATE)

    fun wpmlProfile(m: DroneModel): WpmlDroneProfile {
        val p = prefs
        if (!p.contains("${m.name}.drone")) return WpmlDroneProfile.MAVIC_3E_DOCUMENTED.copy(displayName = "${m.displayName} (perfil M3E sin verificar)")
        return WpmlDroneProfile(m.displayName, p.getInt("${m.name}.drone", 0), p.getInt("${m.name}.droneSub", 0),
            p.getInt("${m.name}.payload", 0), p.getInt("${m.name}.payloadSub", 0), 0, "wide", verifiedAgainstFly = true)
    }

    fun saveWpmlProfile(m: DroneModel, p: WpmlDroneProfile) {
        prefs.edit().putInt("${m.name}.drone", p.droneEnumValue).putInt("${m.name}.droneSub", p.droneSubEnumValue)
            .putInt("${m.name}.payload", p.payloadEnumValue).putInt("${m.name}.payloadSub", p.payloadSubEnumValue).apply()
    }

    fun exportOptions(m: DroneModel, name: String) = WpmlExportOptions(wpmlProfile(m), missionName = name, heightOffsetM = heightOffsetM)

    /** Crea el driver adecuado al modelo (o el simulador). */
    fun createController(m: DroneModel, simulate: Boolean, plan: FlightPlan, name: String): Result<IDroneController> {
        if (simulate) {
            val home = plan.takeoff ?: plan.waypoints.first().position
            return Result.success(SimulatedDroneController(home).also { simulation = it })
        }
        simulation = null
        val opts = exportOptions(m, name)
        return when (m.driver) {
            DriverKind.WPML_EXPORT -> Result.success(WpmlExportController(opts, AndroidKmzSink(appContext)))
            DriverKind.MSDK_V4, DriverKind.MSDK_V5 ->
                if (SdkDrivers.supports(m.driver)) Result.success(SdkDrivers.create(appContext, m.driver, opts, File(appContext.filesDir, "kmz")))
                else Result.failure(IllegalStateException("${m.displayName} usa ${m.driver}; esta app es el sabor '${SdkDrivers.flavorName}'. Instala el otro sabor, o exporta KMZ."))
            DriverKind.SIMULATOR -> Result.failure(IllegalStateException("Usa la casilla Simulación"))
        }
    }
}
