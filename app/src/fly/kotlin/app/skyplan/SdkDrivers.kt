package app.skyplan

import android.content.Context
import android.graphics.SurfaceTexture
import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.IDroneController
import app.skyplan.wpml.WpmlExportOptions
import java.io.Closeable
import java.io.File

/** Sabor fly: sin SDK de DJI. Exporta KMZ para DJI Fly (Mavic 3, Air 3S, Mini 5 Pro) y ofrece el simulador. */
object SdkDrivers : SdkDriverProvider {
    override val flavorName = "fly"
    override fun supports(kind: DriverKind) = false
    override fun create(context: Context, kind: DriverKind, options: WpmlExportOptions, workDir: File): IDroneController =
        error("Este sabor no incluye SDK de DJI")
    override fun registerSdk(context: Context, status: (String) -> Unit) = status("Sabor sin SDK: usa exportación KMZ o simulación")
    override fun attachVideo(context: Context, texture: SurfaceTexture, width: Int, height: Int): Closeable? = null
}
