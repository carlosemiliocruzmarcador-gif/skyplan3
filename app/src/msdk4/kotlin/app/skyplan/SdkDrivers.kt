package app.skyplan

import android.content.Context
import android.graphics.SurfaceTexture
import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.IDroneController
import app.skyplan.driver.msdk4.Msdk4Controller
import app.skyplan.driver.msdk4.Msdk4Registrar
import app.skyplan.driver.msdk4.Msdk4Video
import app.skyplan.wpml.WpmlExportOptions
import java.io.Closeable
import java.io.File

/** Sabor msdk4: Mavic 2 Enterprise y Air 2S. */
object SdkDrivers : SdkDriverProvider {
    override val flavorName = "msdk4"
    override fun supports(kind: DriverKind) = kind == DriverKind.MSDK_V4
    override fun create(context: Context, kind: DriverKind, options: WpmlExportOptions, workDir: File): IDroneController = Msdk4Controller()
    override fun registerSdk(context: Context, status: (String) -> Unit) = Msdk4Registrar.register(context, status)
    override fun attachVideo(context: Context, texture: SurfaceTexture, width: Int, height: Int): Closeable? = Msdk4Video.attach(context, texture, width, height)
}
