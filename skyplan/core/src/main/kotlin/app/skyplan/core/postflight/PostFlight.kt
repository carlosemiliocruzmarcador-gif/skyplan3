package app.skyplan.core.postflight

import app.skyplan.core.model.LatLng
import app.skyplan.core.model.LocalProjection
import app.skyplan.core.planner.FlightPlan
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class JpegInfo(
    val isJpeg: Boolean,
    val hasExif: Boolean,
    val gps: LatLng?,
    val gpsAltitudeM: Double?,
    val hasXmp: Boolean,
    /** Altura relativa que DJI escribe en XMP (drone-dji:RelativeAltitude). */
    val xmpRelativeAltitudeM: Double?,
    val xmpGimbalPitchDeg: Double?,
    val xmpGimbalYawDeg: Double?,
)

/** Lector mínimo de segmentos APP1 (EXIF GPS + XMP) de un JPEG, sin dependencias. NO modifica el archivo. */
object JpegMetadata {
    private val EMPTY = JpegInfo(false, false, null, null, false, null, null, null)

    fun inspect(b: ByteArray): JpegInfo {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return EMPTY
        var hasExif = false; var gps: LatLng? = null; var alt: Double? = null
        var xmp: String? = null
        var i = 2
        while (i + 4 <= b.size) {
            if (b[i] != 0xFF.toByte()) break
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break           // SOS / EOI: terminan los metadatos
            if (marker == 0xFF) { i++; continue }
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > b.size) break
            val start = i + 4; val end = i + 2 + len
            if (marker == 0xE1) {
                if (startsWith(b, start, "Exif\u0000\u0000")) {
                    hasExif = true
                    parseExif(b, start + 6, end)?.let { gps = it.first; alt = it.second }
                } else if (startsWith(b, start, "http://ns.adobe.com/xap/1.0/\u0000")) {
                    xmp = String(b, start + 29, end - start - 29, Charsets.UTF_8)
                }
            }
            i = end
        }
        fun attr(name: String) = xmp?.let { Regex("drone-dji:$name\\s*=\\s*\"([^\"]+)\"|<drone-dji:$name>([^<]+)<").find(it) }
            ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.replace("+", "")?.toDoubleOrNull()
        return JpegInfo(true, hasExif, gps, alt, xmp != null, attr("RelativeAltitude"), attr("GimbalPitchDegree"), attr("GimbalYawDegree"))
    }

    private fun startsWith(b: ByteArray, off: Int, s: String) =
        off + s.length <= b.size && s.indices.all { b[off + it] == s[it].code.toByte() }

    private fun parseExif(b: ByteArray, tiffStart: Int, end: Int): Pair<LatLng?, Double?>? {
        if (tiffStart + 8 > end) return null
        val order = when { b[tiffStart] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN; b[tiffStart] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN; else -> return null }
        val bb = ByteBuffer.wrap(b, 0, end).order(order)
        fun u16(p: Int) = bb.getShort(p).toInt() and 0xFFFF
        fun u32(p: Int) = bb.getInt(p).toLong() and 0xFFFFFFFFL
        val ifd0 = tiffStart + u32(tiffStart + 4).toInt()
        fun findTag(ifd: Int, tag: Int): Int? {
            if (ifd + 2 > end) return null
            val n = u16(ifd)
            for (k in 0 until n) { val e = ifd + 2 + 12 * k; if (e + 12 > end) return null; if (u16(e) == tag) return e }
            return null
        }
        val gpsPtr = findTag(ifd0, 0x8825) ?: return null
        val gpsIfd = tiffStart + u32(gpsPtr + 8).toInt()
        fun rationals(entry: Int, n: Int): DoubleArray {
            val p = tiffStart + u32(entry + 8).toInt()
            return DoubleArray(n) { val num = u32(p + 8 * it); val den = u32(p + 8 * it + 4); if (den == 0L) 0.0 else num.toDouble() / den }
        }
        fun ref(entry: Int) = b[entry + 8].toInt().toChar()
        val latE = findTag(gpsIfd, 2); val lngE = findTag(gpsIfd, 4)
        var pos: LatLng? = null
        if (latE != null && lngE != null) {
            val la = rationals(latE, 3); val lo = rationals(lngE, 3)
            var lat = la[0] + la[1] / 60 + la[2] / 3600; var lng = lo[0] + lo[1] / 60 + lo[2] / 3600
            if (findTag(gpsIfd, 1)?.let(::ref) == 'S') lat = -lat
            if (findTag(gpsIfd, 3)?.let(::ref) == 'W') lng = -lng
            if (lat in -90.0..90.0 && lng in -180.0..180.0) pos = LatLng(lat, lng)
        }
        val altE = findTag(gpsIfd, 6)
        val alt = altE?.let { val p = tiffStart + u32(it + 8).toInt(); val den = u32(p + 4); if (den == 0L) null else u32(p).toDouble() / den }
        return pos to alt
    }
}

data class PhotoMeta(val name: String, val info: JpegInfo)

data class AuditReport(
    val plannedShots: Int,
    val photosFound: Int,
    val withoutExifGps: List<String>,
    val withoutXmp: List<String>,
    val notJpeg: List<String>,
    /** Fotos planificadas sin ninguna foto a menos de [toleranceM] metros. */
    val missingShotIndices: List<Int>,
    /** Fotos con GPS que no corresponden a ningún punto planificado (p. ej. tránsito). */
    val unmatchedPhotos: List<String>,
) {
    val readyForProcessing: Boolean get() = withoutExifGps.isEmpty() && notJpeg.isEmpty() && missingShotIndices.isEmpty()
}

/** Compara las fotos descargadas de la microSD con el plan: huecos, metadatos faltantes, fotos sobrantes. */
object PostFlightAudit {
    fun audit(plan: FlightPlan, photos: List<PhotoMeta>, toleranceM: Double = 8.0): AuditReport {
        val proj = LocalProjection(plan.shots.firstOrNull()?.position ?: plan.waypoints.first().position)
        val shotXy = plan.shots.map { proj.toEnu(it.position) }
        val covered = BooleanArray(plan.shots.size)
        val unmatched = ArrayList<String>()
        for (p in photos) {
            val g = p.info.gps ?: continue
            val xy = proj.toEnu(g)
            var best = -1; var bestD = Double.MAX_VALUE
            for (i in shotXy.indices) { val d = shotXy[i].dist(xy); if (d < bestD) { bestD = d; best = i } }
            if (best >= 0 && bestD <= toleranceM) covered[best] = true else unmatched += p.name
        }
        return AuditReport(
            plannedShots = plan.shots.size, photosFound = photos.size,
            withoutExifGps = photos.filter { it.info.isJpeg && it.info.gps == null }.map { it.name },
            withoutXmp = photos.filter { it.info.isJpeg && !it.info.hasXmp }.map { it.name },
            notJpeg = photos.filter { !it.info.isJpeg }.map { it.name },
            missingShotIndices = plan.shots.indices.filter { !covered[it] }.map { plan.shots[it].index },
            unmatchedPhotos = unmatched,
        )
    }
}
