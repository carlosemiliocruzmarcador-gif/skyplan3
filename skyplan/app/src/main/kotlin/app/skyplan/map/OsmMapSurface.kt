package app.skyplan.map

// osmdroid 6.1.x. Compilado contra el código fuente de osmdroid; no ejecutado en un dispositivo real.
// Elegido porque guarda teselas en disco (caché pasiva) sin API key. Para Mapbox/MapLibre reimplementa MapSurface.

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.preference.PreferenceManager
import android.view.View
import app.skyplan.core.model.LatLng
import app.skyplan.core.offline.BBox
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.TileSourcePolicy
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import java.io.File

fun createMapSurface(context: Context): MapSurface = OsmMapSurface(context)

class OsmMapSurface(private val ctx: Context) : MapSurface {
    private val map: MapView
    private var tap: (LatLng) -> Unit = {}
    private var polygonOverlay: Overlay? = null
    private var routeOverlay: Polyline? = null
    private var shotsOverlay: Polyline? = null
    private val markers = HashMap<String, Marker>()
    private val vertexMarkers = ArrayList<Marker>()
    private var satellite = false

    /** Imágenes satelitales de Esri (solo para visualizar; la descarga masiva está desactivada por su política). */
    private val esri = object : OnlineTileSourceBase(
        "Esri World Imagery", 0, 19, 256, ".jpg",
        arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"),
        "Imagery © Esri, Maxar, Earthstar Geographics",
        TileSourcePolicy(2, TileSourcePolicy.FLAG_NO_BULK),
    ) {
        // Esri usa el orden z/y/x (no z/x/y)
        override fun getTileURLString(pMapTileIndex: Long): String =
            baseUrl + MapTileIndex.getZoom(pMapTileIndex) + "/" + MapTileIndex.getY(pMapTileIndex) + "/" + MapTileIndex.getX(pMapTileIndex)
    }

    /**
     * Capa que recibe los toques. Debe estar SIEMPRE la última (arriba): osmdroid entrega el toque de arriba abajo y los
     * polígonos/líneas se quedan con los toques que caen sobre ellos, así que si esta capa estuviera debajo, dejarías
     * de poder añadir vértices dentro de un polígono ya dibujado.
     */
    private val eventsOverlay = MapEventsOverlay(object : MapEventsReceiver {
        override fun singleTapConfirmedHelper(p: GeoPoint): Boolean { tap(LatLng(p.latitude, p.longitude)); return true }
        override fun longPressHelper(p: GeoPoint) = false
    })

    init {
        Configuration.getInstance().apply {
            load(ctx, PreferenceManager.getDefaultSharedPreferences(ctx))
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.filesDir, "osmdroid")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
            tileFileSystemCacheMaxBytes = 2L * 1024 * 1024 * 1024        // hasta 2 GB de caché offline
            tileFileSystemCacheTrimBytes = 1_800L * 1024 * 1024
        }
        map = MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            minZoomLevel = 3.0
            maxZoomLevel = 20.0
            controller.setZoom(16.0)
            controller.setCenter(GeoPoint(-20.64, -65.20))
            overlays.add(eventsOverlay)
        }
        setSatellite(true)
    }

    override val view: View get() = map
    override val attribution: String get() = if (satellite) "Imagery © Esri, Maxar, Earthstar Geographics" else "© OpenStreetMap contributors"
    override fun setOnTap(listener: (LatLng) -> Unit) { tap = listener }

    override fun setSatellite(on: Boolean) {
        satellite = on
        map.setTileSource(if (on) esri else TileSourceFactory.MAPNIK)
        map.invalidate()
    }

    /** Mantiene la capa de toques arriba y redibuja. Llamar tras cualquier cambio de overlays. */
    private fun refresh() {
        map.overlays.remove(eventsOverlay)
        map.overlays.add(eventsOverlay)
        map.invalidate()
    }

    private fun dot(color: Int) = ShapeDrawable(OvalShape()).apply {
        intrinsicWidth = 34; intrinsicHeight = 34
        paint.color = color
    }

    override fun showPolygon(points: List<LatLng>, closed: Boolean) {
        polygonOverlay?.let { map.overlays.remove(it) }
        polygonOverlay = null
        if (points.size >= 2) {
            val gp = points.map { GeoPoint(it.lat, it.lng) }
            polygonOverlay = if (closed && points.size >= 3) Polygon(map).apply {
                this.points = gp; fillPaint.color = Color.argb(60, 255, 140, 0); outlinePaint.color = Color.rgb(255, 140, 0); outlinePaint.strokeWidth = 5f
                setInfoWindow(null)
            } else Polyline(map).apply {
                setPoints(gp); outlinePaint.color = Color.rgb(255, 140, 0); outlinePaint.strokeWidth = 5f; setInfoWindow(null)
            }
            map.overlays.add(0, polygonOverlay)      // debajo de todo lo demás
        }
        refresh()
    }

    override fun showVertices(points: List<LatLng>) {
        vertexMarkers.forEach { map.overlays.remove(it) }
        vertexMarkers.clear()
        points.forEachIndexed { i, p ->
            val m = Marker(map).apply {
                position = GeoPoint(p.lat, p.lng)
                icon = dot(if (i == 0) Color.rgb(0, 170, 80) else Color.rgb(255, 140, 0))
                title = "Vértice ${i + 1}"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setInfoWindow(null)
            }
            vertexMarkers += m; map.overlays.add(m)
        }
        refresh()
    }

    override fun showRoute(points: List<LatLng>) {
        routeOverlay?.let { map.overlays.remove(it) }
        routeOverlay = if (points.size < 2) null else Polyline(map).apply {
            setPoints(points.map { GeoPoint(it.lat, it.lng) }); outlinePaint.color = Color.rgb(255, 255, 255); outlinePaint.strokeWidth = 4f; setInfoWindow(null)
        }
        routeOverlay?.let { map.overlays.add(it) }
        refresh()
    }

    /** Fotos: línea punteada (un punto por foto) para no crear miles de Markers. */
    override fun showShots(points: List<LatLng>) {
        shotsOverlay?.let { map.overlays.remove(it) }
        shotsOverlay = if (points.isEmpty()) null else Polyline(map).apply {
            setPoints(points.map { GeoPoint(it.lat, it.lng) }); outlinePaint.color = Color.argb(200, 0, 220, 90)
            outlinePaint.strokeWidth = 12f; outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(1f, 20f), 0f)
            outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND; setInfoWindow(null)
        }
        shotsOverlay?.let { map.overlays.add(it) }
        refresh()
    }

    override fun showMarker(id: String, p: LatLng?, title: String) {
        markers.remove(id)?.let { map.overlays.remove(it) }
        if (p != null) {
            val m = Marker(map).apply {
                position = GeoPoint(p.lat, p.lng); this.title = title; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); setInfoWindow(null)
            }
            markers[id] = m; map.overlays.add(m)
        }
        refresh()
    }

    override fun fitTo(points: List<LatLng>) {
        if (points.isEmpty()) return
        if (points.size == 1) { centerOn(points[0], 17.0); return }
        val box = BoundingBox.fromGeoPoints(points.map { GeoPoint(it.lat, it.lng) })
        map.post { map.zoomToBoundingBox(box, true, 120) }
    }

    override fun centerOn(p: LatLng, zoom: Double) {
        map.controller.setZoom(zoom)
        map.controller.animateTo(GeoPoint(p.lat, p.lng))
    }

    /**
     * Descarga masiva de teselas. El servidor estándar de OpenStreetMap y el de Esri la restringen y osmdroid lanza
     * TileSourcePolicyException: en ese caso se informa y se recomienda la caché pasiva (osmdroid guarda en disco cada
     * tesela que ves con internet, hasta 2 GB). Con un proveedor que lo permita (servidor propio, MapTiler, Mapbox con
     * licencia) cambia el tile source y esta descarga funcionará.
     */
    override fun downloadOffline(b: BBox, zMin: Int, zMax: Int, onProgress: (Int, Int) -> Unit, onDone: (Boolean, String) -> Unit) {
        var total = 0
        try {
            CacheManager(map).downloadAreaAsync(ctx, BoundingBox(b.north, b.east, b.south, b.west), zMin, zMax, object : CacheManager.CacheManagerCallback {
                override fun onTaskComplete() = onDone(true, "Caché de mapa descargada")
                override fun onTaskFailed(errors: Int) = onDone(false, "Descarga con $errors errores")
                override fun updateProgress(progress: Int, currentZoomLevel: Int, zoomMin: Int, zoomMax: Int) = onProgress(progress, total)
                override fun downloadStarted() = Unit
                override fun setPossibleTilesInArea(t: Int) { total = t }
            })
        } catch (e: Exception) {
            onDone(false, "El proveedor de mapa no permite descarga masiva. Con internet, recorre la zona (z14–z18) en el mapa: se guarda sola en el teléfono.")
        }
    }

    override fun onResume() = map.onResume()
    override fun onPause() = map.onPause()
}
