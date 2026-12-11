package cz.kuba.meridian

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper

/**
 * GPS rádia: poloha každou sekundu → počítadla Knihy jízd ([Drive]) a Meridian (navigace, počasí).
 * 4.5.1: jedno GPS pro celou aplikaci. Běží i s Meridianem na pozadí (drží ho služba Jízda),
 * dřív se vypínalo při každém přepnutí na jinou aplikaci a km se nepočítaly.
 */
object Gps : LocationListener {
    /** Meridian (okno) – poloha, rychlost km/h (-1 = neznámá), směr (-1 = neznámý). */
    @Volatile var sink: ((Double, Double, Int, Int) -> Unit)? = null
    private var lm: LocationManager? = null
    private var running = false

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(context: Context) {
        if (running) return
        try {
            val m = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm = m
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            m.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
            running = true
        } catch (e: Exception) {
            // Rádio bez GPS nebo bez oprávnění: Meridian zůstane u poslední známé polohy.
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        try { lm?.removeUpdates(this) } catch (e: Exception) { }
        running = false
    }

    override fun onLocationChanged(l: Location) {
        val kmh = if (l.hasSpeed()) l.speed * 3.6f else null
        Drive.gpsFix(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else null, kmh, l.time)
        sink?.invoke(l.latitude, l.longitude, kmh?.toInt() ?: -1, if (l.hasBearing()) l.bearing.toInt() else -1)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}
