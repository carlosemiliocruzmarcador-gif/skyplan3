package app.skyplan

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import app.skyplan.core.camera.DriverKind
import app.skyplan.core.drone.IDroneController
import app.skyplan.driver.msdk5.Msdk5Controller
import app.skyplan.driver.msdk5.Msdk5Registrar
import app.skyplan.driver.msdk5.Msdk5Video
import app.skyplan.wpml.WpmlExportOptions
import java.io.Closeable
import java.io.File

/** Sabor msdk5: Mini 4 Pro (RC-N2) y Mavic 3 Enterprise. */
object SdkDrivers : SdkDriverProvider {
    override val flavorName = "msdk5"
    override fun supports(kind: DriverKind) = kind == DriverKind.MSDK_V5
    override fun create(context: Context, kind: DriverKind, options: WpmlExportOptions, workDir: File): IDroneController = Msdk5Controller(options, workDir)
    override fun registerSdk(context: Context, status: (String) -> Unit) = Msdk5Registrar.init(context, status)
    override fun attachVideo(context: Context, texture: SurfaceTexture, width: Int, height: Int): Closeable? = Msdk5Video.attach(Surface(texture), width, height)
}
