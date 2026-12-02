package tech.mmarca.openwatch.wear.vendor.samsung

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import tech.mmarca.openwatch.wear.sources.SourceFailure

@RunWith(AndroidJUnit4::class)
class SamsungHealthPlatformTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val component = ComponentName("com.samsung.android.service.health", "Tracking")
    private var errors = 0

    /** A started platform client and the connection the system holds for it, connected to a plain binder. */
    private fun connected(): ServiceConnection {
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(
            Intent("com.samsung.android.service.health.wear.sts.ACTION_SERVICE").setPackage(component.packageName),
            component,
            Binder(),
        )
        assertTrue(SamsungHealthPlatform(app, Handler(Looper.getMainLooper())) { errors++ }.start())
        shadowOf(Looper.getMainLooper()).idle()
        return shadowOf(app).boundServiceConnections.single()
    }

    @Test
    fun `a lost connection is no failure while the platform can still come back`() {
        val connection = connected()

        connection.onServiceDisconnected(component)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SamsungHealthPlatform.RECONNECT_TIMEOUT_MILLIS - 1))
        connection.onServiceConnected(component, Binder())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))

        assertEquals(0, errors)
    }

    @Test
    fun `a lost connection that never comes back fails every tracker once`() {
        val connection = connected()

        connection.onServiceDisconnected(component)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SamsungHealthPlatform.RECONNECT_TIMEOUT_MILLIS))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))

        assertEquals(1, errors)
    }

    @Test
    fun `only a service the system image ships is bound`() {
        assertTrue(SamsungHealthPlatform.isSystemApp(ApplicationInfo.FLAG_SYSTEM))
        assertTrue(SamsungHealthPlatform.isSystemApp(ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
        // A store app that took the package name on another watch.
        assertFalse(SamsungHealthPlatform.isSystemApp(ApplicationInfo.FLAG_HAS_CODE))
    }

    @Test
    fun `error 1 is the platform's refusal of this app, every other code a plain failure`() {
        // What the platform answered with Developer Mode off (its log: isPermitted false).
        assertEquals(SourceFailure.NOT_PERMITTED, SamsungHealthPlatform.failureOf(1))
        for (code in listOf(0, 2, 3, -1)) assertEquals("code $code", SourceFailure.OTHER, SamsungHealthPlatform.failureOf(code))
    }

    @Test
    fun `a callback that claims an absurd count fails the read, not the allocation`() {
        val parcel = Parcel.obtain()
        try {
            parcel.writeInt(Int.MAX_VALUE)
            parcel.setDataPosition(0)

            val read = runCatching { SamsungHealthPlatform.readPoints(parcel) }

            assertTrue(read.exceptionOrNull() is IllegalStateException)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `a point that claims too many values fails the read too`() {
        val parcel = Parcel.obtain()
        try {
            parcel.writeInt(1) // one point
            parcel.writeInt(1) // present
            parcel.writeLong(1_000L)
            parcel.writeInt(SamsungHealthPlatform.MAX_VALUES + 1)
            parcel.setDataPosition(0)

            assertTrue(runCatching { SamsungHealthPlatform.readPoints(parcel) }.exceptionOrNull() is IllegalStateException)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `an empty callback reads as no points`() {
        val parcel = Parcel.obtain()
        try {
            parcel.writeInt(0)
            parcel.setDataPosition(0)

            assertEquals(0, SamsungHealthPlatform.readPoints(parcel).size)
        } finally {
            parcel.recycle()
        }
    }
}
