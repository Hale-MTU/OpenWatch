package tech.mmarca.openwatch.features.watches.huawei

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.huawei.HuaweiBandInfo
import tech.mmarca.openwatch.devices.huawei.HuaweiStore
import tech.mmarca.openwatch.navigation.DeviceDetail
import tech.mmarca.openwatch.navigation.routeHandle
import tech.mmarca.openwatch.util.MainDispatcherRule

/** The Huawei panel says what the band is, as it said at its last session. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HuaweiWatchPanelViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val store = HuaweiStore(FakeDeviceStateRepository(), testSeal())

    private fun viewModel() = HuaweiWatchPanelViewModel(routeHandle(DeviceDetail("band")), store, mainDispatcherRule.dispatcherProvider)

    @Test
    fun `a band never asked shows nothing of itself`() {
        val band = viewModel().band.value

        assertNull(band.model)
        assertNull(band.software)
        assertFalse(band.refused)
    }

    @Test
    fun `the band's short name, its software and its charging, read again on a refresh`() {
        val viewModel = viewModel()
        store.putBandInfo("band", HuaweiBandInfo("Candy-B19FB", "6.0.0.125(SP7C00M02)", hardwareVersion = null, name = "CDY-B19"))
        store.putCharging("band", true)
        store.putRefused("band", true)

        viewModel.refresh()

        val band = viewModel.band.value
        assertEquals("CDY-B19", band.model)
        assertEquals("6.0.0.125(SP7C00M02)", band.software)
        assertEquals(true, band.charging)
        assertTrue(band.refused)
    }
}
