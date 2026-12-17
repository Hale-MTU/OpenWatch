package tech.mmarca.openwatch.wear.workout

import android.app.AppOpsManager
import android.app.Application
import android.location.LocationManager
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class GpsAccessTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val locations = shadowOf(app.getSystemService(LocationManager::class.java))
    private val appOps = shadowOf(app.getSystemService(AppOpsManager::class.java))
    private val access = GpsAccess(app)

    private fun setOp(mode: Int) = appOps.setMode(AppOpsManager.OPSTR_FINE_LOCATION, Process.myUid(), app.packageName, mode)

    @Test
    fun `nothing is wrong while Location is on and the app may use it`() {
        locations.setLocationEnabled(true)
        setOp(AppOpsManager.MODE_ALLOWED)
        assertNull(access.problem())
    }

    @Test
    fun `Location switched off is named first, then a location withheld from the service`() {
        setOp(AppOpsManager.MODE_IGNORED)
        locations.setLocationEnabled(false)
        assertEquals(GpsProblem.LOCATION_OFF, access.problem())

        locations.setLocationEnabled(true)
        assertEquals(GpsProblem.NEEDS_APP, access.problem())
    }
}
