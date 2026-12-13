package app.skyplan.core.io

import app.skyplan.core.model.LatLng
import app.skyplan.core.model.PolygonUtils
import app.skyplan.core.model.Vec2
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

enum class FeatureKind { POLYGON, POLYLINE, POINT }

data class GeoFeature(val name: String, val kind: FeatureKind, val points: List<LatLng>, val holeCount: Int = 0)

class GeoImportException(message: String) : Exception(message)

/** Fachada: elige el importador por extensión (.kml, .kmz, .shp, .zip con .shp). */
object GeoImport {
    fun parse(fileName: String, bytes: ByteArray): List<GeoFeature> {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val out = when (ext) {
            "kml" -> KmlImporter.parseKml(ByteArrayInputStream(bytes))
            "kmz" -> KmlImporter.parseKmz(ByteArrayInputStream(bytes))
            "shp" -> ShapefileImporter.parse(bytes)
            "zip" -> parseZip(bytes)
            else -> throw GeoImportException("Formato no soportado: .$ext (usa .kml, .kmz, .shp o .zip con .shp)")
        }
        if (out.isEmpty()) throw GeoImportException("El archivo no contiene polígonos, líneas ni puntos")
        return out
    }

    private fun parseZip(bytes: ByteArray): List<GeoFeature> {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                if (!e.isDirectory && e.name.lowercase().endsWith(".shp")) return ShapefileImporter.parse(z.readBytes())
            }
        }
        throw GeoImportException("El .zip no contiene ningún .shp")
    }
}

object KmlImporter {
    fun parseKmz(input: InputStream): List<GeoFeature> {
        ZipInputStream(input).use { z ->
            var fallback: ByteArray? = null
            while (true) {
                val e = z.nextEntry ?: break
                val n = e.name.lowercase()
                if (e.isDirectory || !n.endsWith(".kml")) continue
                if (n == "doc.kml" || !n.contains('/')) return parseKml(ByteArrayInputStream(z.readBytes()))
                if (fallback == null) fallback = z.readBytes()
            }
            fallback?.let { return parseKml(ByteArrayInputStream(it)) }
        }
        throw GeoImportException("El .kmz no contiene ningún .kml")
    }

    fun parseKml(input: InputStream): List<GeoFeature> {
        val factory = DocumentBuilderFactory.newInstance()
        // Anti-XXE (no todas las implementaciones, p. ej. Android, soportan todos los flags)
        for ((k, v) in listOf("http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false)) {
            try { factory.setFeature(k, v) } catch (_: Exception) { }
        }
        val doc = try { factory.newDocumentBuilder().apply { setErrorHandler(null) }.parse(input) } catch (e: Exception) { throw GeoImportException("KML inválido: ${e.message}") }
        val out = ArrayList<GeoFeature>()
        val placemarks = doc.getElementsByTagName("Placemark")
        for (i in 0 until placemarks.length) {
            val pm = placemarks.item(i) as Element
            val name = childText(pm, "name") ?: "Elemento ${i + 1}"
            collectGeometries(pm, name, out)
        }
        return out
    }

    private fun collectGeometries(node: Node, name: String, out: MutableList<GeoFeature>) {
        var c = node.firstChild
        while (c != null) {
            if (c is Element) when (c.tagName.substringAfter(':')) {
                "Polygon" -> {
                    val outer = firstDescendant(c, "outerBoundaryIs")?.let { firstDescendant(it, "coordinates") }
                    val holes = descendants(c, "innerBoundaryIs").size
                    outer?.textContent?.let { parseCoords(it) }?.let { pts ->
                        val ring = PolygonUtils.normalizeRing(pts)
                        if (ring.size >= 3) out += GeoFeature(name, FeatureKind.POLYGON, ring, holes)
                    }
                }
                "LineString" -> firstDescendant(c, "coordinates")?.textContent?.let { parseCoords(it) }
                    ?.takeIf { it.size >= 2 }?.let { out += GeoFeature(name, FeatureKind.POLYLINE, it) }
                "Point" -> firstDescendant(c, "coordinates")?.textContent?.let { parseCoords(it) }
                    ?.firstOrNull()?.let { out += GeoFeature(name, FeatureKind.POINT, listOf(it)) }
                else -> collectGeometries(c, name, out)   // MultiGeometry, Folder anidados, etc.
            }
            c = c.nextSibling
        }
    }

    private fun parseCoords(text: String): List<LatLng> =
        text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { tok ->
            val p = tok.split(',')
            if (p.size < 2) throw GeoImportException("Coordenada inválida: '$tok'")
            try { LatLng(p[1].toDouble(), p[0].toDouble()) } catch (e: Exception) { throw GeoImportException("Coordenada inválida: '$tok'") }
        }

    private fun childText(e: Element, tag: String): String? {
        var c = e.firstChild
        while (c != null) { if (c is Element && c.tagName == tag) return c.textContent.trim().ifEmpty { null }; c = c.nextSibling }
        return null
    }
    private fun descendants(e: Element, tag: String): List<Element> {
        val l = e.getElementsByTagName(tag); return (0 until l.length).map { l.item(it) as Element }
    }
    private fun firstDescendant(e: Element, tag: String) = descendants(e, tag).firstOrNull()
}

/** Lector de Shapefile (.shp): Point, PolyLine, Polygon y sus variantes Z/M. Solo coordenadas geográficas WGS84. */
object ShapefileImporter {
    fun parse(bytes: ByteArray): List<GeoFeature> {
        if (bytes.size < 100) throw GeoImportException("Shapefile truncado")
        val bb = ByteBuffer.wrap(bytes)
        bb.order(ByteOrder.BIG_ENDIAN)
        if (bb.getInt(0) != 9994) throw GeoImportException("No es un .shp (código de archivo inválido)")
        val declared = bb.getInt(24) * 2
        val end = minOf(bytes.size, if (declared > 100) declared else bytes.size)
        val out = ArrayList<GeoFeature>()
        var pos = 100
        var rec = 0
        while (pos + 8 <= end) {
            bb.order(ByteOrder.BIG_ENDIAN)
            val contentBytes = bb.getInt(pos + 4) * 2
            val start = pos + 8
            if (start + contentBytes > bytes.size) throw GeoImportException("Registro #${rec + 1} truncado")
            bb.order(ByteOrder.LITTLE_ENDIAN)
            val type = bb.getInt(start)
            rec++
            when (type) {
                0 -> Unit
                1, 11, 21 -> out += GeoFeature("Punto $rec", FeatureKind.POINT, listOf(ll(bb.getDouble(start + 4), bb.getDouble(start + 12))))
                3, 13, 23, 5, 15, 25 -> parts(bb, start, rec, polygon = type in listOf(5, 15, 25), out)
                8, 18, 28 -> Unit  // MultiPoint: ignorado
                else -> throw GeoImportException("Tipo de forma no soportado: $type")
            }
            pos = start + contentBytes
        }
        return out
    }

    private fun parts(bb: ByteBuffer, start: Int, rec: Int, polygon: Boolean, out: MutableList<GeoFeature>) {
        val numParts = bb.getInt(start + 36)
        val numPoints = bb.getInt(start + 40)
        val partsOff = start + 44
        val ptsOff = partsOff + 4 * numParts
        val idx = IntArray(numParts) { bb.getInt(partsOff + 4 * it) }
        fun point(i: Int) = ll(bb.getDouble(ptsOff + 16 * i), bb.getDouble(ptsOff + 16 * i + 8))
        val rings = (0 until numParts).map { p ->
            val a = idx[p]; val b = if (p + 1 < numParts) idx[p + 1] else numPoints
            (a until b).map(::point)
        }
        if (!polygon) { rings.forEachIndexed { i, r -> if (r.size >= 2) out += GeoFeature("Línea $rec.${i + 1}", FeatureKind.POLYLINE, r) }; return }
        // ESRI: anillos exteriores en sentido horario (área firmada < 0 en x=lon,y=lat); huecos antihorarios
        val outers = rings.filter { signedArea(it) < 0 }
        val holes = rings.size - outers.size
        outers.forEachIndexed { i, r ->
            val ring = PolygonUtils.normalizeRing(r)
            if (ring.size >= 3) out += GeoFeature("Polígono $rec.${i + 1}", FeatureKind.POLYGON, ring, if (i == 0) holes else 0)
        }
    }

    private fun signedArea(r: List<LatLng>) = PolygonUtils.signedArea(r.map { Vec2(it.lng, it.lat) })

    private fun ll(x: Double, y: Double): LatLng {
        if (x !in -180.0..180.0 || y !in -90.0..90.0)
            throw GeoImportException("Coordenadas fuera de rango lon/lat: ($x, $y). El shapefile parece estar proyectado; reproyecta a WGS84 (EPSG:4326).")
        return LatLng(y, x)
    }
}
