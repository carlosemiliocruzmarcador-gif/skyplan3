package app.skyplan.platform

import android.content.Context
import android.content.pm.PackageManager

/** Lee la App Key de DJI que quedó incrustada en el APK (meta-data del manifest) para diagnosticar «app key was not provided». */
object AppKey {
    private const val META = "com.dji.sdk.API_KEY"

    @Suppress("DEPRECATION")
    fun read(c: Context): String? = try {
        c.packageManager.getApplicationInfo(c.packageName, PackageManager.GET_META_DATA).metaData?.getString(META)?.trim()
    } catch (_: Exception) { null }

    /** true si hay una clave que parece real (no vacía, no el marcador «none» del sabor sin SDK). */
    fun isPresent(c: Context): Boolean = read(c).let { !it.isNullOrEmpty() && it != "none" }

    /** Descripción segura (no muestra la clave completa). */
    fun describe(c: Context): String {
        val k = read(c)
        return when {
            k.isNullOrEmpty() -> "VACÍA (el APK se compiló sin clave)"
            k == "none" -> "no aplica"
            else -> "presente, ${k.length} caracteres, termina en …${k.takeLast(4)}"
        }
    }
}
