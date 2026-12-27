package tech.mmarca.openwatch.devices.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import tech.mmarca.openwatch.devices.core.R as CoreR

/**
 * The phone's GPS for a watch's workout: a location foreground service, started when a watch
 * asks for the phone's location and stopped when none asks any more. Each fix, once a
 * second, goes to whoever uses it ([ServicePhoneGps]); none is kept. Its notification says the
 * location is in use.
 */
@AndroidEntryPoint
class PhoneGpsService : Service() {

    @Inject
    lateinit var gps: ServicePhoneGps

    private val listener = LocationListener { location ->
        gps.onFix(
            PhoneFix(
                timeMillis = location.time,
                latitude = location.latitude,
                longitude = location.longitude,
                altitude = location.altitude.takeIf { location.hasAltitude() },
                speed = location.speed.takeIf { location.hasSpeed() },
                bearing = location.bearing.takeIf { location.hasBearing() },
                accuracy = location.accuracy.takeIf { location.hasAccuracy() },
            ),
        )
    }

    // The type is an inlined constant that ServiceCompat drops below Android 10, where none is needed.
    @SuppressLint("MissingPermission", "InlinedApi")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Null only if Android started it with the app's process gone, which it is told not to.
        val use = gps.shown ?: return START_NOT_STICKY.also { stopSelf() }
        val channel = NotificationChannel(use.channelId, getString(use.channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(use), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        }
        if (started.isFailure || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            use.log("gps service could not start: ${started.exceptionOrNull()?.let { it::class.simpleName } ?: "no permission"}")
            stopSelf()
            return START_NOT_STICKY
        }
        gps.isUp = true
        // Asked for and let go of again before it was up.
        if (!gps.isUsed) return START_NOT_STICKY.also { stopSelf() }
        val locations = getSystemService(LocationManager::class.java)
        runCatching { locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MILLIS, 0f, listener, Looper.getMainLooper()) }
            .onFailure {
                use.log("gps updates refused: ${it::class.simpleName}")
                stopSelf()
            }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        gps.isUp = false
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(listener) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(use: PhoneGpsUse): Notification =
        NotificationCompat.Builder(this, use.channelId)
            .setSmallIcon(CoreR.drawable.ic_stat_activity_recording)
            .setContentTitle(getString(use.notification))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private companion object {
        const val NOTIFICATION_ID = 2061
        const val INTERVAL_MILLIS = 1_000L
    }
}
