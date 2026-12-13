package app.skyplan.core.terrain

import app.skyplan.core.model.LatLng
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Fuente de elevación (MSNM ortométrica, p. ej. SRTM/EGM96). `null` = sin dato. */
fun interface ElevationProvider {
    fun elevationM(p: LatLng): Double?
}

/**
 * Lector SRTM `.hgt` (SRTM1 3601² o SRTM3 1201²), big-endian int16, mapeado en memoria
 * (no copia los 25 MB de un tile al heap) con interpolación bilineal.
 * Los valores de SRTM son ortométricos (EGM96): por eso el planificador trabaja en altura
 * RELATIVA al despegue, donde el geoide se cancela.
 */
class SrtmHgtProvider(private val dir: File, private val maxTiles: Int = 4) : ElevationProvider, Closeable {
    private class Tile(val data: ShortBuffer, val n: Int)

    private val cache = object : LinkedHashMap<String, Tile?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Tile?>) = size > maxTiles
    }

    @Synchronized
    override fun elevationM(p: LatLng): Double? {
        val la = floor(p.lat).toInt()
        val lo = floor(p.lng).toInt()
        val name = String.format(
            "%s%02d%s%03d.hgt", if (la >= 0) "N" else "S", kotlin.math.abs(la), if (lo >= 0) "E" else "W", kotlin.math.abs(lo))
        if (!cache.containsKey(name)) cache[name] = load(File(dir, name))
        val t = cache[name] ?: return null
        val row = (la + 1 - p.lat) * (t.n - 1)   // fila 0 = borde norte
        val col = (p.lng - lo) * (t.n - 1)
        val r0 = floor(row).toInt().coerceIn(0, t.n - 2)
        val c0 = floor(col).toInt().coerceIn(0, t.n - 2)
        val fr = row - r0
        val fc = col - c0
        val z00 = at(t, r0, c0); val z01 = at(t, r0, c0 + 1)
        val z10 = at(t, r0 + 1, c0); val z11 = at(t, r0 + 1, c0 + 1)
        if (z00 == VOID || z01 == VOID || z10 == VOID || z11 == VOID) return null
        return z00 * (1 - fr) * (1 - fc) + z01 * (1 - fr) * fc + z10 * fr * (1 - fc) + z11 * fr * fc
    }

    private fun at(t: Tile, r: Int, c: Int): Int = t.data.get(r * t.n + c).toInt()

    private fun load(f: File): Tile? {
        if (!f.isFile) return null
        val samples = f.length() / 2
        val n = sqrt(samples.toDouble()).roundToInt()
        if (n.toLong() * n != samples || (n != 1201 && n != 3601)) return null
        RandomAccessFile(f, "r").use { raf ->
            val map = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length())
            return Tile(map.asShortBuffer(), n)
        }
    }

    @Synchronized override fun close() = cache.clear()

    private companion object { const val VOID = -32768 }
}
