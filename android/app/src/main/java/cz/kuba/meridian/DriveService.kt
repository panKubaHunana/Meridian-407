package cz.kuba.meridian

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * 4.5.1: Služba Jízda (jako DriveService v Dashi) – drží GPS a sledování zapalování zapnuté,
 * i když je vpředu jiná aplikace (Mapy.com, YouTube Music). Bez ní Android aplikaci na pozadí
 * posílá polohu jen pár za hodinu a km by se nepočítaly.
 */
class DriveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Drive.init(this)
        Upload.init(this)
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Jízda", NotificationManager.IMPORTANCE_MIN))
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Meridian")
                .setContentText("Kniha jízd počítá jízdu")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            Gps.start(this)
        } catch (e: Exception) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        Drive.save()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "drive"

        fun start(context: Context) {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
            try {
                context.startForegroundService(Intent(context, DriveService::class.java))
            } catch (e: Exception) {
                // Systém službu teď nepovolí; GPS poběží aspoň s oknem Meridianu.
            }
        }
    }
}
