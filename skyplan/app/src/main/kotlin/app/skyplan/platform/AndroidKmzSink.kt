package app.skyplan.platform

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.skyplan.wpml.KmzSink
import app.skyplan.wpml.WpmlMission
import java.io.File

/** Guarda los .kmz en Descargas/SkyPlan (MediaStore en Android 10+; carpeta pública o privada en versiones previas). */
class AndroidKmzSink(private val context: Context) : KmzSink {
    override fun save(mission: WpmlMission): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, mission.fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.google-earth.kmz")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SkyPlan")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                ?: error("No se pudo crear el archivo en Descargas")
            context.contentResolver.openOutputStream(uri)!!.use { it.write(mission.kmz) }
            return "Descargas/SkyPlan/${mission.fileName}"
        }
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SkyPlan")
        val dir = if (pub.isDirectory || pub.mkdirs()) pub else (context.getExternalFilesDir(null) ?: context.filesDir)
        File(dir, mission.fileName).writeBytes(mission.kmz)
        return File(dir, mission.fileName).absolutePath
    }
}
