package app.skyplan.core

import app.skyplan.core.io.*
import app.skyplan.core.model.*
import app.skyplan.core.offline.*
import app.skyplan.core.planner.*
import app.skyplan.core.camera.CameraCatalog
import app.skyplan.core.postflight.*
import app.skyplan.core.terrain.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.*
import kotlin.test.*

class IoTerrainOfflineTest {
    private val kml = """<?xml version="1.0"?>
<kml xmlns="http://www.opengis.net/kml/2.2"><Document><Folder>
 <Placemark><name>Lote A</name><Polygon><outerBoundaryIs><LinearRing><coordinates>
   -65.20,-20.64,0 -65.19,-20.64,0 -65.19,-20.63,0 -65.20,-20.63,0 -65.20,-20.64,0</coordinates></LinearRing></outerBoundaryIs>
   <innerBoundaryIs><LinearRing><coordinates>-65.198,-20.638,0 -65.196,-20.638,0 -65.196,-20.636,0 -65.198,-20.638,0</coordinates></LinearRing></innerBoundaryIs></Polygon></Placemark>
 <Placemark><name>Camino</name><LineString><coordinates>-65.2,-20.6 -65.1,-20.6</coordinates></LineString></Placemark>
 <Placemark><name>Despegue</name><Point><coordinates>-65.2,-20.64,0</coordinates></Point></Placemark>
 <Placemark><name>Multi</name><MultiGeometry><Point><coordinates>-65.3,-20.5</coordinates></Point></MultiGeometry></Placemark>
</Folder></Document></kml>"""

    @Test fun kmlParsesPolygonHoleLinePoint() {
        val f = KmlImporter.parseKml(kml.byteInputStream())
        assertEquals(listOf("Lote A", "Camino", "Despegue", "Multi"), f.map { it.name })
        val poly = f[0]
        assertEquals(FeatureKind.POLYGON, poly.kind); assertEquals(4, poly.points.size); assertEquals(1, poly.holeCount)
        assertEquals(LatLng(-20.64, -65.20), poly.points[0])                  // KML es lon,lat
        assertEquals(FeatureKind.POLYLINE, f[1].kind); assertEquals(FeatureKind.POINT, f[2].kind)
    }

    @Test fun kmzAndDispatcherWork() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> z.putNextEntry(ZipEntry("doc.kml")); z.write(kml.toByteArray()); z.closeEntry() }
        assertEquals(4, GeoImport.parse("lote.kmz", bos.toByteArray()).size)
        assertEquals(4, GeoImport.parse("LOTE.KML", kml.toByteArray()).size)
        assertFailsWith<GeoImportException> { GeoImport.parse("x.gpx", ByteArray(3)) }
        assertFailsWith<GeoImportException> { GeoImport.parse("bad.kml", "<kml><oops".toByteArray()) }
    }

    @Test fun kmlRejectsDoctype() {   // protección XXE
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><kml><Placemark><name>&e;</name></Placemark></kml>"""
        assertFailsWith<GeoImportException> { KmlImporter.parseKml(evil.byteInputStream()) }
    }

    private fun shp(type: Int, parts: List<List<Pair<Double, Double>>>, projected: Boolean = false): ByteArray {
        val pts = parts.flatten()
        val content = 4 + 32 + 4 + 4 + 4 * parts.size + 16 * pts.size
        val total = 100 + 8 + content
        val bb = ByteBuffer.allocate(total)
        bb.order(ByteOrder.BIG_ENDIAN).putInt(9994); bb.position(24); bb.putInt(total / 2)
        bb.order(ByteOrder.LITTLE_ENDIAN).putInt(1000).putInt(type)
        bb.position(100); bb.order(ByteOrder.BIG_ENDIAN).putInt(1).putInt(content / 2)
        bb.order(ByteOrder.LITTLE_ENDIAN).putInt(type)
        repeat(4) { bb.putDouble(0.0) }
        bb.putInt(parts.size).putInt(pts.size)
        var idx = 0; parts.forEach { bb.putInt(idx); idx += it.size }
        pts.forEach { bb.putDouble(if (projected) it.first * 1e5 else it.first).putDouble(if (projected) it.second * 1e5 else it.second) }
        return bb.array()
    }

    @Test fun shapefilePolygonWithHole() {
        val outerCW = listOf(-65.20 to -20.64, -65.20 to -20.63, -65.19 to -20.63, -65.19 to -20.64, -65.20 to -20.64)   // horario
        val holeCCW = listOf(-65.198 to -20.638, -65.196 to -20.638, -65.196 to -20.636, -65.198 to -20.638)
        val f = ShapefileImporter.parse(shp(5, listOf(outerCW, holeCCW)))
        assertEquals(1, f.size); assertEquals(FeatureKind.POLYGON, f[0].kind); assertEquals(4, f[0].points.size); assertEquals(1, f[0].holeCount)
        assertEquals(LatLng(-20.64, -65.20), f[0].points[0])
        val line = ShapefileImporter.parse(shp(3, listOf(listOf(-65.2 to -20.6, -65.1 to -20.6))))
        assertEquals(FeatureKind.POLYLINE, line[0].kind)
        val ex = assertFailsWith<GeoImportException> { ShapefileImporter.parse(shp(5, listOf(outerCW), projected = true)) }
        assertTrue("reproyecta" in ex.message!!)
        assertFailsWith<GeoImportException> { ShapefileImporter.parse(ByteArray(120)) }
    }

    @Test fun importedPolygonFeedsThePlanner() {
        val f = GeoImport.parse("a.kml", kml.toByteArray()).first { it.kind == FeatureKind.POLYGON }
        val plan = SurveyPlanner.planArea(f.points, SurveyParams(CameraCatalog.MAVIC_3, AltitudeSpec.Agl(100.0)))
        assertTrue(plan.stats.lineCount > 5 && plan.shots.isNotEmpty())
    }

    // ---------------------------------------------------------------- GeoTIFF
    private fun tiff(compress: Boolean, predictor: Boolean, float: Boolean = false, projected: Boolean = false): ByteArray {
        val w = 20; val h = 10; val rps = 4
        fun v(r: Int, c: Int) = 1000 + r * 10 + c
        val bpp = if (float) 4 else 2
        val strips = (0 until (h + rps - 1) / rps).map { s ->
            val rows = minOf(rps, h - s * rps)
            val raw = ByteBuffer.allocate(rows * w * bpp).order(ByteOrder.LITTLE_ENDIAN)
            for (r in 0 until rows) {
                var prev = 0
                for (c in 0 until w) {
                    val x = v(s * rps + r, c)
                    val out = if (predictor && c > 0) x - prev else x
                    prev = x
                    if (float) raw.putFloat(out.toFloat()) else raw.putShort(out.toShort())
                }
            }
            if (!compress) raw.array() else ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { it.write(raw.array()) } }.toByteArray()
        }
        class E(val tag: Int, val type: Int, val count: Int, val data: ByteArray)
        fun s(vararg x: Int) = ByteBuffer.allocate(2 * x.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> x.forEach { b.putShort(it.toShort()) } }.array()
        fun l(vararg x: Int) = ByteBuffer.allocate(4 * x.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> x.forEach { b.putInt(it) } }.array()
        fun d(vararg x: Double) = ByteBuffer.allocate(8 * x.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> x.forEach { b.putDouble(it) } }.array()
        val entries = ArrayList<E>()
        entries += E(256, 3, 1, s(w)); entries += E(257, 3, 1, s(h)); entries += E(258, 3, 1, s(bpp * 8))
        entries += E(259, 3, 1, s(if (compress) 8 else 1)); entries += E(262, 3, 1, s(1))
        entries += E(273, 4, strips.size, ByteArray(0)); entries += E(277, 3, 1, s(1)); entries += E(278, 3, 1, s(rps))
        entries += E(279, 4, strips.size, l(*strips.map { it.size }.toIntArray()))
        if (predictor) entries += E(317, 3, 1, s(2))
        entries += E(339, 3, 1, s(if (float) 3 else 2))
        entries += E(33550, 12, 3, d(0.01, 0.01, 0.0)); entries += E(33922, 12, 6, d(0.0, 0.0, 0.0, -65.30, -20.50, 0.0))
        entries += E(34735, 3, 8, s(1, 1, 0, 1, 1024, 0, 1, if (projected) 1 else 2))
        entries.sortBy { it.tag }
        val ifdSize = 2 + 12 * entries.size + 4
        var extra = 8 + ifdSize
        val extraOffsets = HashMap<Int, Int>()
        val extraData = ByteArrayOutputStream()
        entries.forEach { e ->
            if (e.tag != 273 && e.data.size > 4) { extraOffsets[e.tag] = extra + extraData.size(); extraData.write(e.data) }
        }
        extraOffsets[273] = extra + extraData.size(); extraData.write(ByteArray(4 * strips.size))
        val stripBase = extra + extraData.size()
        val offs = ArrayList<Int>(); var o = stripBase; strips.forEach { offs += o; o += it.size }
        val file = ByteBuffer.allocate(o).order(ByteOrder.LITTLE_ENDIAN)
        file.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        file.putShort(entries.size.toShort())
        entries.forEach { e ->
            file.putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
            val inline = e.tag != 273 && e.data.size <= 4
            if (inline) { file.put(e.data); repeat(4 - e.data.size) { file.put(0) } } else file.putInt(extraOffsets[e.tag]!!)
        }
        file.putInt(0)
        val ed = extraData.toByteArray()
        // parchea StripOffsets dentro de ed
        val so = extraOffsets[273]!! - extra
        offs.forEachIndexed { i, off -> ByteBuffer.wrap(ed).order(ByteOrder.LITTLE_ENDIAN).putInt(so + 4 * i, off) }
        file.put(ed); strips.forEach { file.put(it) }
        return file.array()
    }

    private fun tmp(name: String, bytes: ByteArray) = File.createTempFile(name, ".tif").apply { writeBytes(bytes); deleteOnExit() }

    @Test fun geoTiffReadsAllVariants() {
        for ((comp, pred, flt) in listOf(Triple(false, false, false), Triple(true, false, false), Triple(true, true, false), Triple(false, false, true))) {
            GeoTiffElevationProvider(tmp("dem", tiff(comp, pred, flt))).use { dem ->
                assertEquals(20, dem.width); assertEquals(10, dem.height)
                fun at(r: Int, c: Int) = dem.elevationM(LatLng(-20.50 - (r + 0.5) * 0.01, -65.30 + (c + 0.5) * 0.01))
                assertEquals(1035.0, at(3, 5)!!, 1e-6, "comp=$comp pred=$pred float=$flt")
                assertEquals(1000.0 + 9 * 10 + 19, at(9, 19)!!, 1e-6)            // última franja (2 filas)
                assertEquals(1000.0 + 4 * 10 + 7, at(4, 7)!!, 1e-6)              // primera fila de la 2.ª franja
                // punto medio entre 4 píxeles = promedio bilineal
                val mid = dem.elevationM(LatLng(-20.50 - 4 * 0.01, -65.30 + 6 * 0.01))!!
                assertEquals((1000 + 30 + 5 + 1000 + 30 + 6 + 1000 + 40 + 5 + 1000 + 40 + 6) / 4.0, mid, 1e-6)
                assertNull(dem.elevationM(LatLng(-19.0, -65.25)))                // fuera del raster
            }
        }
    }

    @Test fun geoTiffRejectsProjectedDem() {
        val ex = assertFailsWith<GeoTiffException> { GeoTiffElevationProvider(tmp("utm", tiff(false, false, projected = true))) }
        assertTrue("proyectado" in ex.message!!)
        assertFailsWith<GeoTiffException> { GeoTiffElevationProvider(tmp("junk", ByteArray(64))) }
    }

    @Test fun compositeFallsBack() {
        val a = ElevationProvider { null }; val b = ElevationProvider { 123.0 }
        assertEquals(123.0, CompositeElevationProvider(listOf(a, b)).elevationM(LatLng(0.0, 0.0)))
    }

    // ---------------------------------------------------------------- offline
    @Test fun tileMathMatchesSlippyMapConventions() {
        assertEquals(0, TilePlanner.tileX(-180.0, 3)); assertEquals(7, TilePlanner.tileX(179.99, 3))
        // Greenwich / ecuador a z=1 => (1,1) por convención XYZ (norte arriba)
        assertEquals(1, TilePlanner.tileX(0.0, 1)); assertEquals(1, TilePlanner.tileY(-0.0001, 1))
        // Camargo (-20.64, -65.20) a z=12: valores de la fórmula estándar XYZ (comprobados con Python)
        assertEquals(1306, TilePlanner.tileX(-65.20, 12)); assertEquals(2288, TilePlanner.tileY(-20.64, 12))
    }

    @Test fun tilePlanningCountsAndSrtmNames() {
        val b = TilePlanner.bbox(listOf(LatLng(-20.64, -65.20), LatLng(-20.63, -65.19)), 150.0)
        assertTrue(b.south < -20.64 && b.north > -20.63 && b.west < -65.20 && b.east > -65.19)
        val n = TilePlanner.count(b, 12, 17)
        assertEquals(n, TilePlanner.tiles(b, 12, 17).count().toLong())
        assertTrue(n in 50..5000)
        assertEquals(listOf("S21W066"), TilePlanner.srtmTileNames(b))
        assertEquals(setOf("S21W066", "S21W065", "S20W066", "S20W065"), TilePlanner.srtmTileNames(BBox(-20.9, -65.9, -19.9, -64.9)).toSet())
    }

    @Test fun srtmDownloaderFetchesAndGunzips() {
        val server = File.createTempFile("srv", "").apply { delete(); mkdirs() }
        val n = 1201
        val raw = ByteBuffer.allocate(n * n * 2).apply { for (i in 0 until n * n) putShort(2500) }.array()
        File(server, "S21").mkdirs()
        GZIPOutputStream(File(server, "S21/S21W066.hgt.gz").outputStream()).use { it.write(raw) }
        val out = File.createTempFile("hgt", "").apply { delete(); mkdirs() }
        val got = SrtmDownloader(out, server.toURI().toString().trimEnd('/')).ensure(listOf("S21W066", "S21W065"))
        assertEquals(listOf("S21W066"), got)                               // S21W065 no existe (404) => omitido
        SrtmHgtProvider(out).use { assertEquals(2500.0, it.elevationM(LatLng(-20.5, -65.5))!!, 1e-9) }
    }

    // ---------------------------------------------------------------- post-vuelo
    private fun jpeg(lat: Double?, lng: Double?, xmp: Boolean): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (lat != null && lng != null) {
            fun rat(v: Double): ByteArray { val deg = v.toInt(); val m = ((v - deg) * 60).toInt(); val sec = (((v - deg) * 60 - m) * 60 * 10000).toLong()
                return ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).putInt(deg).putInt(1).putInt(m).putInt(1).putInt(sec.toInt()).putInt(10000).array() }
            val t = ByteBuffer.allocate(300).order(ByteOrder.BIG_ENDIAN)
            t.put('M'.code.toByte()).put('M'.code.toByte()).putShort(42).putInt(8)
            t.putShort(1).putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(26).putInt(0)   // IFD0: GPS ptr -> 26
            t.putShort(4)                                                                        // GPS IFD en 26: 4 entradas
            val dataBase = 26 + 2 + 4 * 12 + 4
            t.putShort(1).putShort(2).putInt(2).put((if (lat < 0) 'S' else 'N').code.toByte()).put(0).put(0).put(0)
            t.putShort(2).putShort(5).putInt(3).putInt(dataBase)
            t.putShort(3).putShort(2).putInt(2).put((if (lng < 0) 'W' else 'E').code.toByte()).put(0).put(0).put(0)
            t.putShort(4).putShort(5).putInt(3).putInt(dataBase + 24)
            t.putInt(0).put(rat(Math.abs(lat))).put(rat(Math.abs(lng)))
            val body = "Exif\u0000\u0000".toByteArray() + t.array().copyOf(dataBase + 48)
            o.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte())); o.write(body)
        }
        if (xmp) {
            val x = ("http://ns.adobe.com/xap/1.0/\u0000" + "<x drone-dji:RelativeAltitude=\"+100.2\" drone-dji:GimbalPitchDegree=\"-90.0\"/>").toByteArray()
            o.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((x.size + 2) shr 8).toByte(), (x.size + 2).toByte())); o.write(x)
        }
        o.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 0xFF.toByte(), 0xD9.toByte()))
        return o.toByteArray()
    }

    @Test fun jpegMetadataReadsGpsAndDjiXmp() {
        val i = JpegMetadata.inspect(jpeg(-20.64, -65.2, xmp = true))
        assertTrue(i.isJpeg && i.hasExif && i.hasXmp)
        assertEquals(-20.64, i.gps!!.lat, 1e-4); assertEquals(-65.2, i.gps!!.lng, 1e-4)
        assertEquals(100.2, i.xmpRelativeAltitudeM!!, 1e-9); assertEquals(-90.0, i.xmpGimbalPitchDeg!!, 1e-9)
        assertFalse(JpegMetadata.inspect(byteArrayOf(1, 2, 3, 4)).isJpeg)
        val bare = JpegMetadata.inspect(jpeg(null, null, xmp = false)); assertTrue(bare.isJpeg && !bare.hasExif && bare.gps == null)
    }

    @Test fun auditFindsGapsAndMissingMetadata() {
        val proj = LocalProjection(LatLng(-20.64, -65.20))
        val plan = SurveyPlanner.planArea(listOf(Vec2(0.0, 0.0), Vec2(200.0, 0.0), Vec2(200.0, 100.0), Vec2(0.0, 100.0)).map(proj::toLatLng),
            SurveyParams(CameraCatalog.MAVIC_3, AltitudeSpec.Agl(100.0)))
        val photos = plan.shots.filter { it.index != 7 && it.index != 8 }.map {
            PhotoMeta("P${it.index}.JPG", JpegMetadata.inspect(jpeg(it.position.lat, it.position.lng, true)))
        } + PhotoMeta("NOGPS.JPG", JpegMetadata.inspect(jpeg(null, null, false)))
        val r = PostFlightAudit.audit(plan, photos)
        assertEquals(listOf(7, 8), r.missingShotIndices)
        assertEquals(listOf("NOGPS.JPG"), r.withoutExifGps)
        assertFalse(r.readyForProcessing)
        val full = PostFlightAudit.audit(plan, plan.shots.map { PhotoMeta("P${it.index}.JPG", JpegMetadata.inspect(jpeg(it.position.lat, it.position.lng, true))) })
        assertTrue(full.readyForProcessing, "faltan: ${full.missingShotIndices}")
    }
}
