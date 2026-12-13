package app.skyplan.core.model

import kotlin.math.*

/** Coordenada geográfica WGS84 en grados decimales. */
data class LatLng(val lat: Double, val lng: Double) {
    init {
        require(lat in -90.0..90.0) { "Latitud fuera de rango: $lat" }
        require(lng in -180.0..180.0) { "Longitud fuera de rango: $lng" }
    }
}

/** Vector 2D en un plano local ENU (x = este, y = norte), en metros. */
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec2(x * k, y * k)
    infix fun dot(o: Vec2) = x * o.x + y * o.y
    fun norm() = hypot(x, y)
    fun dist(o: Vec2) = (this - o).norm()
}

/** Azimut en grados [0,360) medido desde el norte en sentido horario. */
fun azimuthDeg(from: Vec2, to: Vec2): Double =
    (Math.toDegrees(atan2(to.x - from.x, to.y - from.y)) + 360.0) % 360.0

/**
 * Proyección tangente local (ENU) con radios de curvatura WGS84 en el origen.
 * Error < 1 cm/km en áreas de decenas de km² — de sobra para fotogrametría con dron.
 */
class LocalProjection(val origin: LatLng) {
    private val lat0 = Math.toRadians(origin.lat)
    private val w = sqrt(1.0 - E2 * sin(lat0).pow(2))
    private val mPerDegLat = Math.toRadians(1.0) * A * (1.0 - E2) / (w * w * w)
    private val mPerDegLng = Math.toRadians(1.0) * A * cos(lat0) / w

    fun toEnu(p: LatLng) = Vec2((p.lng - origin.lng) * mPerDegLng, (p.lat - origin.lat) * mPerDegLat)
    fun toLatLng(v: Vec2) = LatLng(origin.lat + v.y / mPerDegLat, origin.lng + v.x / mPerDegLng)

    companion object {
        const val A = 6378137.0
        const val E2 = 0.00669437999014
    }
}

object PolygonUtils {
    /** Área en m² de un polígono geográfico (proyección tangente local; exacta para parcelas y lotes). */
    fun areaM2(ring: List<LatLng>): Double {
        val r = normalizeRing(ring)
        if (r.size < 3) return 0.0
        val proj = LocalProjection(LatLng(r.map { it.lat }.average(), r.map { it.lng }.average()))
        return kotlin.math.abs(signedArea(r.map(proj::toEnu)))
    }

    /** Longitud en metros de una polilínea geográfica. */
    fun lengthM(line: List<LatLng>): Double {
        if (line.size < 2) return 0.0
        val proj = LocalProjection(line.first())
        val e = line.map(proj::toEnu)
        return (0 until e.size - 1).sumOf { e[it].dist(e[it + 1]) }
    }

    /** Área con signo (positiva = antihorario). */
    fun signedArea(p: List<Vec2>): Double {
        var s = 0.0
        for (i in p.indices) { val a = p[i]; val b = p[(i + 1) % p.size]; s += a.x * b.y - b.x * a.y }
        return s / 2.0
    }

    /** Quita el vértice de cierre duplicado y los vértices consecutivos repetidos. */
    fun normalizeRing(ring: List<LatLng>): List<LatLng> {
        val out = ArrayList<LatLng>()
        for (p in ring) if (out.isEmpty() || out.last() != p) out += p
        if (out.size > 1 && out.first() == out.last()) out.removeAt(out.lastIndex)
        return out
    }

    private fun orient(a: Vec2, b: Vec2, c: Vec2) = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

    private fun properIntersect(a: Vec2, b: Vec2, c: Vec2, d: Vec2): Boolean {
        val o1 = orient(a, b, c); val o2 = orient(a, b, d); val o3 = orient(c, d, a); val o4 = orient(c, d, b)
        return o1 * o2 < 0 && o3 * o4 < 0
    }

    /** O(n²): suficiente para polígonos dibujados a mano (decenas de vértices). */
    fun selfIntersects(p: List<Vec2>): Boolean {
        val n = p.size
        for (i in 0 until n) for (j in i + 1 until n) {
            if (j == i + 1 || (i == 0 && j == n - 1)) continue // aristas adyacentes
            if (properIntersect(p[i], p[(i + 1) % n], p[j], p[(j + 1) % n])) return true
        }
        return false
    }
}
