package app.skyplan.driver.msdk4

import android.content.Context
import android.graphics.SurfaceTexture
import dji.sdk.codec.DJICodecManager
import dji.sdk.camera.VideoFeeder
import java.io.Closeable

/** FPV con DJICodecManager: decodifica el feed primario sobre un SurfaceTexture (TextureView). */
object Msdk4Video {
    fun attach(context: Context, surface: SurfaceTexture, width: Int, height: Int): Closeable? {
        val feed = VideoFeeder.getInstance()?.primaryVideoFeed ?: return null
        val codec = DJICodecManager(context, surface, width, height)
        val listener = VideoFeeder.VideoDataListener { bytes, size -> codec.sendDataToDecoder(bytes, size) }
        feed.addVideoDataListener(listener)
        return Closeable { feed.removeVideoDataListener(listener); codec.cleanSurface(); codec.destroyCodec() }
    }
}
