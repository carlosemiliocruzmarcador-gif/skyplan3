package app.skyplan.driver.msdk5

import android.view.Surface
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.v5.manager.datacenter.MediaDataCenter
import dji.v5.manager.interfaces.ICameraStreamManager
import java.io.Closeable

/** FPV v5: el SDK decodifica el stream directamente sobre una Surface. */
object Msdk5Video {
    fun attach(surface: Surface, width: Int, height: Int): Closeable? {
        val mgr = MediaDataCenter.getInstance().cameraStreamManager ?: return null
        mgr.putCameraStreamSurface(ComponentIndexType.LEFT_OR_MAIN, surface, width, height, ICameraStreamManager.ScaleType.CENTER_INSIDE)
        return Closeable { mgr.removeCameraStreamSurface(surface) }
    }
}
