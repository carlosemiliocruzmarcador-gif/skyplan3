package app.skyplan.core.offline

import app.skyplan.core.model.LatLng
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.model.Vec2
import java.io.File

import java.util.zip.GZIPInputStream
import kotlin.math.*

data class BBox(val south: Double, val west: Double, val north: Double, val east: Double)
data class TileId(val z: Int, val x: Int, val y: Int)

/** Cálculo de qué descargar para trabajar sin internet (mapa base XYZ y DEM SRTM). */
object TilePlanner {
    /** Caja envolvente de [points] ampliada [marginM] metros por lado. */
    fun bbox(points: List<LatLng>, marginM: Double = 150.0): BBox {
        require(points.isNotEmpty())
        val proj = LocalProjection(LatLng(points.map { it.lat }.average(), points.map { it.lng }.average()))
        val e = points.map(proj::toEnu)
        val sw = proj.toLatLng(Vec2(e.minOf { it.x } - marginM, e.minOf { it.y } - marginM))
        val ne = proj.toLatLng(Vec2(e.maxOf { it.x } + marginM, e.maxOf { it.y } + marginM))
        return BBox(sw.lat, sw.lng, ne.lat, ne.lng)
    }

    fun tileX(lng: Double, z: Int) = floor((lng + 180.0) / 360.0 * (1 shl z)).toInt().coerceIn(0, (1 shl z) - 1)
    fun tileY(lat: Double, z: Int): Int {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * (1 shl z)).toInt().coerceIn(0, (1 shl z) - 1)
    }

    fun tiles(b: BBox, zMin: Int, zMax: Int): Sequence<TileId> = sequence {
        require(zMin in 0..22 && zMax in zMin..22) { "Zoom inválido" }
        for (z in zMin..zMax) {
            val x0 = tileX(b.west, z); val x1 = tileX(b.east, z)
            val y0 = tileY(b.north, z); val y1 = tileY(b.south, z)
            for (x in x0..x1) for (y in y0..y1) yield(TileId(z, x, y))
        }
    }

    fun count(b: BBox, zMin: Int, zMax: Int): Long {
        var n = 0L
        for (z in zMin..zMax) n += (tileX(b.east, z) - tileX(b.west, z) + 1L) * (tileY(b.south, z) - tileY(b.north, z) + 1L)
        return n
    }

    fun estimateMb(tileCount: Long, avgKb: Double = 18.0) = tileCount * avgKb / 1024.0

    /** Nombres de tiles SRTM (1°×1°) que cubren la caja, p. ej. "S21W066". */
    fun srtmTileNames(b: BBox): List<String> {
        val out = ArrayList<String>()
        for (la in floor(b.south).toInt()..floor(b.north).toInt()) for (lo in floor(b.west).toInt()..floor(b.east).toInt())
            out += srtmName(la, lo)
        return out
    }
    fun srtmName(lat: Int, lng: Int) = String.format("%s%02d%s%03d", if (lat >= 0) "N" else "S", abs(lat), if (lng >= 0) "E" else "W", abs(lng))
}

/**
 * Descarga tiles SRTM1 (.hgt.gz) a una carpeta. Por defecto usa el dataset abierto "skadi" de AWS
 * (https://s3.amazonaws.com/elevation-tiles-prod/skadi/S21/S21W066.hgt.gz); [baseUrl] es inyectable.
 * Usa `URL.openStream()` => acepta http(s) y file: (tests).
 */
class SrtmDownloader(
    private val dir: File,
    private val baseUrl: String = "https://s3.amazonaws.com/elevation-tiles-prod/skadi",
    private val timeoutMs: Int = 20_000,
) {
    /** @return nombres descargados o ya presentes; lanza en fallo de red salvo [skipMissing] (404 = océano). */
    fun ensure(names: List<String>, skipMissing: Boolean = true, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): List<String> {
        dir.mkdirs()
        val ok = ArrayList<String>()
        names.forEachIndexed { i, n ->
            val target = File(dir, "$n.hgt")
            if (!target.isFile) {
                val url = java.net.URI("$baseUrl/${n.substring(0, 3)}/$n.hgt.gz").toURL()
                try {
                    val conn = url.openConnection().apply { connectTimeout = timeoutMs; readTimeout = timeoutMs }
                    val tmp = File(dir, "$n.hgt.part")
                    GZIPInputStream(conn.getInputStream()).use { gz -> tmp.outputStream().use { gz.copyTo(it) } }
                    check(tmp.renameTo(target)) { "No se pudo renombrar $tmp" }
                } catch (e: java.io.FileNotFoundException) {
                    if (!skipMissing) throw e
                    progress(i + 1, names.size); return@forEachIndexed
                }
            }
            ok += n
            progress(i + 1, names.size)
        }
        return ok
    }
}
