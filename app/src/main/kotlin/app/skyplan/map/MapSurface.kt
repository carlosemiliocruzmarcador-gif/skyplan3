package app.skyplan.map

import android.view.View
import app.skyplan.core.model.LatLng
import app.skyplan.core.offline.BBox

/** La UI solo conoce esta interfaz; cambiar de osmdroid a Mapbox/MapLibre es reescribir UN archivo. */
interface MapSurface {
    val view: View
    /** Texto de atribución obligatorio del mapa base actual. */
    val attribution: String
    fun setOnTap(listener: (LatLng) -> Unit)
    fun setSatellite(on: Boolean)
    fun showPolygon(points: List<LatLng>, closed: Boolean)
    /** Círculos numerados sobre cada vértice tocado (feedback inmediato de cada toque). */
    fun showVertices(points: List<LatLng>)
    fun showRoute(points: List<LatLng>)
    fun showShots(points: List<LatLng>)
    fun showMarker(id: String, p: LatLng?, title: String)
    fun fitTo(points: List<LatLng>)
    fun centerOn(p: LatLng, zoom: Double)
    fun downloadOffline(b: BBox, zMin: Int, zMax: Int, onProgress: (done: Int, total: Int) -> Unit, onDone: (ok: Boolean, message: String) -> Unit)
    fun onResume()
    fun onPause()
}
