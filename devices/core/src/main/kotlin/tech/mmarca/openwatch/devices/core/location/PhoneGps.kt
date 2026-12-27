package tech.mmarca.openwatch.devices.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.annotation.StringRes
import androidx.core.location.LocationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/** Where the phone's GPS says it is. What Android did not say of it is null. */
class PhoneFix(
    val timeMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val altitude: Double? = null,
    val speed: Float? = null,
    val bearing: Float? = null,
    val accuracy: Float? = null,
)

/**
 * A family's need of the phone's GPS while a workout on its watch asks for it. While it goes on
 * the phone shows [notification], in the channel [channelId], named [channel]; each fix goes to
 * [onFix], on the main thread. [log] is the family's own, and is told no position.
 */
class PhoneGpsUse(
    val channelId: String,
    @param:StringRes val channel: Int,
    @param:StringRes val notification: Int,
    val log: (String) -> Unit,
    val onFix: (PhoneFix) -> Unit,
)

/** Whether the phone's GPS can be read now. */
enum class PhoneGpsStanding { READY, SWITCHED_OFF, NOT_PERMITTED }

/** The phone's GPS, switched on and read once a second while a watch's workout uses it, and for nothing else. The foreground service in the app, a fake in a test. */
interface PhoneGps {
    fun standing(): PhoneGpsStanding

    /** Where the phone was when anything on it last asked, however long ago; null without the permission. Nothing is switched on for it. */
    fun lastKnown(): PhoneFix?

    fun start(use: PhoneGpsUse)

    /** Ends [use]; without any other the GPS is let go of. */
    fun stop(use: PhoneGpsUse)
}

/** [PhoneGps] as the app runs it: [PhoneGpsService], up from the first use to the last. */
@Singleton
class ServicePhoneGps @Inject constructor(@param:ApplicationContext private val context: Context) : PhoneGps {

    private val uses = CopyOnWriteArrayList<PhoneGpsUse>()

    /** The use the notification speaks of, kept past its end: a service Android starts late must still say what it was for. */
    @Volatile
    internal var shown: PhoneGpsUse? = null
        private set

    /** Whether the service has shown its notification. Stopped before that, Android ends the app: it is left to stop itself. */
    @Volatile
    internal var isUp = false

    internal val isUsed: Boolean get() = uses.isNotEmpty()

    override fun standing(): PhoneGpsStanding = when {
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED -> PhoneGpsStanding.NOT_PERMITTED
        !LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java)) -> PhoneGpsStanding.SWITCHED_OFF
        else -> PhoneGpsStanding.READY
    }

    // A provider the permission does not open throws, and is passed by.
    @SuppressLint("MissingPermission")
    override fun lastKnown(): PhoneFix? {
        val manager = context.getSystemService(LocationManager::class.java)
        if (standing() != PhoneGpsStanding.READY) return null
        val last = manager.allProviders.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time } ?: return null
        return PhoneFix(
            timeMillis = last.time,
            latitude = last.latitude,
            longitude = last.longitude,
            altitude = last.altitude.takeIf { last.hasAltitude() },
            accuracy = last.accuracy.takeIf { last.hasAccuracy() },
        )
    }

    override fun start(use: PhoneGpsUse) {
        uses.addIfAbsent(use)
        show(use)
    }

    override fun stop(use: PhoneGpsUse) {
        if (!uses.remove(use)) return
        val left = uses.lastOrNull()
        when {
            left != null -> if (shown === use) show(left)
            isUp -> {
                // The next one is not up until it says so, however soon it is asked for.
                isUp = false
                runCatching { context.stopService(Intent(context, PhoneGpsService::class.java)) }
            }
        }
    }

    internal fun onFix(fix: PhoneFix) = uses.forEach { it.onFix(fix) }

    private fun show(use: PhoneGpsUse) {
        shown = use
        runCatching { context.startForegroundService(Intent(context, PhoneGpsService::class.java)) }
            .onFailure { use.log("gps service not started: ${it::class.simpleName}") }
    }
}
