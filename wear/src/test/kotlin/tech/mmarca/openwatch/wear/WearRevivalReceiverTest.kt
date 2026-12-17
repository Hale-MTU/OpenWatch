package tech.mmarca.openwatch.wear

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The phone connecting brings a dead service back, and leaves a running one alone. */
@RunWith(AndroidJUnit4::class)
@Config(application = OpenWatchWearApplication::class)
class WearRevivalReceiverTest {

    private val app: OpenWatchWearApplication = ApplicationProvider.getApplicationContext()

    private object RunningService : WearGraph.Host {
        override fun replan() = Unit
        override fun onWornChanged(wanted: Boolean) = Unit
        override fun onWorkoutChanged() = Unit
        override fun onSettingsChanged() = Unit
    }

    private fun grantBluetooth() = shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)

    private fun started(action: String = BluetoothDevice.ACTION_ACL_CONNECTED): Intent? {
        WearRevivalReceiver().onReceive(app, Intent(action))
        return shadowOf(app).nextStartedService
    }

    @Test
    fun `a phone that connects starts a service that is not running`() {
        grantBluetooth()

        assertEquals(WearAppService::class.java.name, started()?.component?.className)
    }

    @Test
    fun `a running service, another action and a missing grant start nothing`() {
        assertNull(started())
        grantBluetooth()
        assertNull(started(Intent.ACTION_VIEW))
        app.graph.host = RunningService
        assertNull(started())
    }
}
