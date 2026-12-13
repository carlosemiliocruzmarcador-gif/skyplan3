package app.skyplan

import android.content.Context
import android.graphics.SurfaceTexture
import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.IDroneController
import app.skyplan.wpml.WpmlExportOptions
import java.io.Closeable
import java.io.File

/**
 * Lo único que cambia entre sabores. Cada sabor define `object SdkDrivers : SdkDriverProvider` en su propio
 * source set (src/msdk4, src/msdk5) con el MISMO nombre completo, así el código común no sabe qué SDK hay dentro.
 */
interface SdkDriverProvider {
    val flavorName: String
    fun supports(kind: DriverKind): Boolean
    fun create(context: Context, kind: DriverKind, options: WpmlExportOptions, workDir: File): IDroneController
    /** Registra el SDK (llamar solo tras comprobar que DJI Fly/GO no están en uso). */
    fun registerSdk(context: Context, status: (String) -> Unit)
    fun attachVideo(context: Context, texture: SurfaceTexture, width: Int, height: Int): Closeable?
}
