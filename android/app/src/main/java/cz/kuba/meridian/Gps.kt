package cz.kuba.meridian

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper

/** GPS rádia: poloha každou sekundu → Meridian (Kniha jízd, navigace). */
class Gps(context: Context, private val onFix: (Double, Double, Int, Int) -> Unit) : LocationListener {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var running = false

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
            running = true
        } catch (e: Exception) {
            // Rádio bez GPS nebo bez oprávnění: Meridian zůstane u poslední známé polohy.
        }
    }

    fun stop() {
        if (!running) return
        lm.removeUpdates(this)
        running = false
    }

    override fun onLocationChanged(l: Location) {
        val kmh = if (l.hasSpeed()) (l.speed * 3.6f).toInt() else -1
        val hdg = if (l.hasBearing()) l.bearing.toInt() else -1
        onFix(l.latitude, l.longitude, kmh, hdg)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}
