package tech.mmarca.openwatch.devices.core.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.devices.core.R

/** When the foreground service that reads the phone's GPS is asked for, and when it is let go of. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneGpsServiceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val gps = ServicePhoneGps(app)
    private val service = PhoneGpsService::class.java.name
    private val found = mutableListOf<PhoneFix>()

    // Any text of the module's stands for the family's own.
    private fun use() = PhoneGpsUse("workout", R.string.notification_listener_label, R.string.notification_listener_label, {}, found::add)

    private fun startedNow(): String? = shadowOf(app).nextStartedService?.component?.className

    private fun stoppedNow(): String? = shadowOf(app).nextStoppedService?.component?.className

    @Test
    fun `up from the first use to the last, each fix goes to every use`() {
        val first = use()
        val second = use()
        gps.start(first)
        assertEquals(service, startedNow())
        gps.isUp = true
        gps.start(second)
        gps.onFix(PhoneFix(1_000, 40.0, -3.0))
        assertEquals(2, found.size)

        gps.stop(second)
        // The notification speaks of the one that goes on.
        assertTrue(gps.shown === first)
        assertNull(stoppedNow())
        gps.stop(first)
        assertEquals(service, stoppedNow())
        gps.start(first)
        gps.stop(first)
        assertNull(stoppedNow())
        gps.onFix(PhoneFix(2_000, 40.0, -3.0))
        assertEquals(2, found.size)
    }

    @Test
    fun `let go of before it is up, it is not stopped, which would end the app, and is no longer used`() {
        val use = use()
        gps.start(use)
        gps.stop(use)
        assertNull(stoppedNow())
        assertFalse(gps.isUsed)
        assertNotNull(gps.shown)
    }

    @Test
    fun `where the phone was last is known with the permission alone, and starts nothing`() {
        val locations = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        fun last(provider: String, time: Long, latitude: Double) = shadowOf(locations).simulateLocation(
            Location(provider).apply {
                this.time = time
                this.latitude = latitude
                longitude = -3.7
                accuracy = 20f
                elapsedRealtimeNanos = time
            },
        )
        shadowOf(locations).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowOf(locations).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        last(LocationManager.NETWORK_PROVIDER, 2_000, 40.4)
        last(LocationManager.GPS_PROVIDER, 1_000, 41.0)
        assertNull(gps.lastKnown())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(locations).setLocationEnabled(true)
        val known = gps.lastKnown()!!
        assertEquals(2_000L, known.timeMillis)
        assertEquals(40.4, known.latitude, 0.0)
        assertEquals(20f, known.accuracy)
        assertNull(known.altitude)
        assertNull(startedNow())
    }

    @Test
    fun `it stands as the permission and the phone's location switch have it`() {
        assertEquals(PhoneGpsStanding.NOT_PERMITTED, gps.standing())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val locations = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        locations.setLocationEnabled(true)
        assertEquals(PhoneGpsStanding.READY, gps.standing())
        locations.setLocationEnabled(false)
        assertEquals(PhoneGpsStanding.SWITCHED_OFF, gps.standing())
    }
}
