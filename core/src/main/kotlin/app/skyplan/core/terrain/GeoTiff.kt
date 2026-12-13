package app.skyplan.core.terrain

import app.skyplan.core.model.LatLng
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.Inflater
import kotlin.math.floor

class GeoTiffException(message: String) : Exception(message)

/**
 * DEM GeoTIFF en coordenadas geográficas (EPSG:4326 u otro CRS geográfico en grados), 1 banda,
 * int16/uint16/int32/float32, sin compresión o Deflate, organizado en franjas (strips), predictor 1 o 2.
 * Lectura perezosa con caché LRU de franjas: no carga el raster completo en memoria.
 * Para DEMs proyectados (UTM) o con teselas: `gdalwarp -t_srs EPSG:4326` y `gdal_translate -co TILED=NO`.
 */
class GeoTiffElevationProvider(file: File, stripCacheSize: Int = 32) : ElevationProvider, Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val map: MappedByteBuffer = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
    private val order: ByteOrder

    val width: Int; val height: Int
    private val bits: Int; private val sampleFormat: Int; private val compression: Int; private val predictor: Int
    private val rowsPerStrip: Int
    private val stripOffsets: LongArray; private val stripCounts: LongArray
    private val x0: Double; private val y0: Double; private val sx: Double; private val sy: Double
    private val noData: Double?

    private val cache = object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, ByteArray>) = size > stripCacheSize
    }

    init {
        val b0 = map.get(0).toInt().toChar(); val b1 = map.get(1).toInt().toChar()
        order = when ("$b0$b1") { "II" -> ByteOrder.LITTLE_ENDIAN; "MM" -> ByteOrder.BIG_ENDIAN; else -> throw GeoTiffException("No es un TIFF") }
        map.order(order)
        if (map.getShort(2).toInt() != 42) throw GeoTiffException("TIFF clásico requerido (BigTIFF no soportado)")
        val tags = readIfd(map.getInt(4).toLong() and 0xFFFFFFFFL)

        fun num(tag: Int, def: Long? = null): Long = tags[tag]?.let { values(it)[0].toLong() } ?: def ?: throw GeoTiffException("Falta la etiqueta TIFF $tag")
        width = num(256).toInt(); height = num(257).toInt()
        bits = num(258, 16).toInt(); compression = num(259, 1).toInt(); predictor = num(317, 1).toInt()
        sampleFormat = num(339, 1).toInt()
        if (num(277, 1) != 1L) throw GeoTiffException("Solo se admite 1 banda")
        if (tags.containsKey(322) || tags.containsKey(324)) throw GeoTiffException("GeoTIFF en teselas no soportado: usa franjas (TILED=NO)")
        if (compression != 1 && compression != 8 && compression != 32946) throw GeoTiffException("Compresión $compression no soportada (solo ninguna o Deflate)")
        if (predictor !in listOf(1, 2)) throw GeoTiffException("Predictor $predictor no soportado")
        if (!((bits == 16 && sampleFormat in 1..2) || (bits == 32 && sampleFormat in listOf(2, 3)))) throw GeoTiffException("Formato de muestra no soportado: $bits bits, formato $sampleFormat")
        rowsPerStrip = num(278, height.toLong()).toInt()
        stripOffsets = tags[273]?.let { values(it).map { v -> v.toLong() }.toLongArray() } ?: throw GeoTiffException("Faltan StripOffsets")
        stripCounts = tags[279]?.let { values(it).map { v -> v.toLong() }.toLongArray() } ?: throw GeoTiffException("Faltan StripByteCounts")

        val scale = tags[33550]?.let { doubles(it) } ?: throw GeoTiffException("Sin ModelPixelScale: no es un GeoTIFF georreferenciado simple")
        val tie = tags[33922]?.let { doubles(it) } ?: throw GeoTiffException("Sin ModelTiepoint")
        sx = scale[0]; sy = scale[1]
        x0 = tie[3] - tie[0] * sx; y0 = tie[4] + tie[1] * sy
        // GeoKeyDirectory: GTModelType (1024) debe ser 2 = geográfico
        val keys = tags[34735]?.let { values(it).map { v -> v.toInt() } }
        val modelType = keys?.let { k -> (0 until k[3]).map { i -> k.subList(4 + 4 * i, 8 + 4 * i) }.firstOrNull { it[0] == 1024 }?.get(3) }
        if (modelType != null && modelType != 2) throw GeoTiffException("El DEM está proyectado; reproyecta a EPSG:4326 (gdalwarp -t_srs EPSG:4326)")
        // Convención PixelIsArea (por defecto): el valor está en el centro del píxel
        noData = tags[42113]?.let { ascii(it).trim().trim('\u0000').toDoubleOrNull() }
    }

    override fun elevationM(p: LatLng): Double? {
        val col = (p.lng - x0) / sx - 0.5
        val row = (y0 - p.lat) / sy - 0.5
        if (col < 0 || row < 0 || col > width - 1 || row > height - 1) return null
        val c0 = floor(col).toInt().coerceAtMost(width - 2).coerceAtLeast(0)
        val r0 = floor(row).toInt().coerceAtMost(height - 2).coerceAtLeast(0)
        val fc = col - c0; val fr = row - r0
        val z00 = sample(r0, c0) ?: return null; val z01 = sample(r0, c0 + 1) ?: return null
        val z10 = sample(r0 + 1, c0) ?: return null; val z11 = sample(r0 + 1, c0 + 1) ?: return null
        return z00 * (1 - fr) * (1 - fc) + z01 * (1 - fr) * fc + z10 * fr * (1 - fc) + z11 * fr * fc
    }

    @Synchronized private fun sample(r: Int, c: Int): Double? {
        val strip = r / rowsPerStrip
        val data = cache.getOrPut(strip) { decodeStrip(strip) }
        val bytesPer = bits / 8
        val idx = ((r - strip * rowsPerStrip) * width + c) * bytesPer
        val bb = ByteBuffer.wrap(data).order(order)
        val v: Double = when {
            bits == 16 && sampleFormat == 2 -> bb.getShort(idx).toDouble()
            bits == 16 -> (bb.getShort(idx).toInt() and 0xFFFF).toDouble()
            sampleFormat == 3 -> bb.getFloat(idx).toDouble()
            else -> bb.getInt(idx).toDouble()
        }
        if (v.isNaN() || v == -32768.0 || (noData != null && v == noData)) return null
        return v
    }

    private fun decodeStrip(i: Int): ByteArray {
        val rows = minOf(rowsPerStrip, height - i * rowsPerStrip)
        val expected = rows * width * (bits / 8)
        val raw = ByteArray(stripCounts[i].toInt()).also { b -> val d = map.duplicate(); d.position(stripOffsets[i].toInt()); d.get(b) }
        val out = if (compression == 1) raw else ByteArray(expected).also { o ->
            val inf = Inflater()
            inf.setInput(raw)
            var n = 0
            while (n < expected && !inf.finished()) { val k = inf.inflate(o, n, expected - n); if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break; n += k }
            inf.end()
            if (n < expected) throw GeoTiffException("Franja $i Deflate incompleta")
        }
        if (predictor == 2) {
            val bytesPer = bits / 8
            val bb = ByteBuffer.wrap(out).order(order)
            for (r in 0 until rows) for (c in 1 until width) {
                val k = (r * width + c) * bytesPer
                if (bytesPer == 2) bb.putShort(k, (bb.getShort(k) + bb.getShort(k - 2)).toShort()) else bb.putInt(k, bb.getInt(k) + bb.getInt(k - 4))
            }
        }
        return out
    }

    // ---- lectura de IFD
    private class Entry(val type: Int, val count: Int, val valueOffset: Int)

    private fun readIfd(offset: Long): Map<Int, Entry> {
        val n = map.getShort(offset.toInt()).toInt() and 0xFFFF
        val m = HashMap<Int, Entry>()
        for (i in 0 until n) {
            val e = offset.toInt() + 2 + 12 * i
            m[map.getShort(e).toInt() and 0xFFFF] = Entry(map.getShort(e + 2).toInt() and 0xFFFF, map.getInt(e + 4), e + 8)
        }
        return m
    }

    private fun typeSize(t: Int) = when (t) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 4, 9, 11 -> 4; 5, 10, 12 -> 8; 16 -> 8; else -> 1 }
    private fun dataPos(e: Entry): Int = if (typeSize(e.type) * e.count <= 4) e.valueOffset else map.getInt(e.valueOffset)

    private fun values(e: Entry): List<Number> {
        val p = dataPos(e)
        return (0 until e.count).map { i ->
            when (e.type) {
                1, 7 -> (map.get(p + i).toInt() and 0xFF)
                3 -> (map.getShort(p + 2 * i).toInt() and 0xFFFF)
                4 -> (map.getInt(p + 4 * i).toLong() and 0xFFFFFFFFL)
                else -> throw GeoTiffException("Tipo de etiqueta ${e.type} inesperado")
            }
        }
    }
    private fun doubles(e: Entry): List<Double> { val p = dataPos(e); return (0 until e.count).map { map.getDouble(p + 8 * it) } }
    private fun ascii(e: Entry): String { val p = dataPos(e); return String(ByteArray(e.count) { map.get(p + it) }, Charsets.US_ASCII) }

    override fun close() { raf.close(); cache.clear() }
}

/** Prueba proveedores en orden y devuelve el primer dato válido (p. ej. GeoTIFF propio → SRTM). */
class CompositeElevationProvider(private val providers: List<ElevationProvider>) : ElevationProvider {
    override fun elevationM(p: LatLng): Double? { for (e in providers) e.elevationM(p)?.let { return it }; return null }
}
