package app.skyplan.platform

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import app.skyplan.core.model.LatLng

/** Última posición conocida del celular (para «Seguir» y para fijar el punto de despegue). */
object MyLocation {
    fun hasPermission(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun request(a: Activity, code: Int) = a.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), code)

    @Suppress("MissingPermission")
    fun last(c: Context): LatLng? {
        if (!hasPermission(c)) return null
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var best: Location? = null
        for (p in lm.getProviders(true)) {
            val l = try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } ?: continue
            if (best == null || l.time > best.time || l.accuracy < best.accuracy) best = l
        }
        return best?.let { LatLng(it.latitude, it.longitude) }
    }
}
