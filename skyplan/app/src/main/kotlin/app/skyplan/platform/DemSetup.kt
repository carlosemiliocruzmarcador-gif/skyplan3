package app.skyplan.platform

import android.content.Context
import app.skyplan.core.terrain.CompositeElevationProvider
import app.skyplan.core.terrain.ElevationProvider
import app.skyplan.core.terrain.GeoTiffElevationProvider
import app.skyplan.core.terrain.SrtmHgtProvider
import java.io.File
import java.io.InputStream

/** Gestión de DEM local: GeoTIFF propios (prioridad) + SRTM .hgt (descargados para offline). */
object DemSetup {
    fun demDir(c: Context) = File(c.filesDir, "dem").apply { mkdirs() }
    fun srtmDir(c: Context) = File(c.filesDir, "srtm").apply { mkdirs() }

    fun importGeoTiff(c: Context, name: String, input: InputStream): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.lowercase().endsWith(".tif") || it.lowercase().endsWith(".tiff")) it else "$it.tif" }
        val f = File(demDir(c), safe)
        f.outputStream().use { input.copyTo(it) }
        runCatching { GeoTiffElevationProvider(f).close() }.onFailure { f.delete(); throw it }   // valida y rechaza formatos no soportados
        return f
    }

    /** Devuelve null si no hay ningún DEM disponible. [warnings] recoge archivos que no se pudieron abrir. */
    fun provider(c: Context, warnings: MutableList<String> = ArrayList()): ElevationProvider? {
        val list = ArrayList<ElevationProvider>()
        demDir(c).listFiles { f -> f.name.lowercase().let { it.endsWith(".tif") || it.endsWith(".tiff") } }?.sortedBy { it.name }?.forEach { f ->
            try { list += GeoTiffElevationProvider(f) } catch (e: Exception) { warnings += "${f.name}: ${e.message}" }
        }
        if (srtmDir(c).listFiles { f -> f.name.endsWith(".hgt") }?.isNotEmpty() == true) list += SrtmHgtProvider(srtmDir(c))
        return if (list.isEmpty()) null else CompositeElevationProvider(list)
    }
}
