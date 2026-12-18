package tech.mmarca.openwatch.features.watches.huawei

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.devices.huawei.HuaweiBandSettings
import tech.mmarca.openwatch.devices.huawei.HuaweiChoices
import tech.mmarca.openwatch.navigation.HuaweiSettings
import tech.mmarca.openwatch.navigation.routeHandle
import tech.mmarca.openwatch.util.MainDispatcherRule

/** A band's own settings: each change kept and sent, or kept for the band's next link. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HuaweiSettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val saved = mutableListOf<HuaweiChoices>()
    private var held = true

    private fun viewModel() = HuaweiSettingsViewModel(
        routeHandle(HuaweiSettings("band")),
        mainDispatcherRule.dispatcherProvider,
        read = { HuaweiChoices(lowSpo2Alert = 90) },
        takes = { setOf(HuaweiBandSettings.AUTO_SPO2, HuaweiBandSettings.LOW_SPO2_ALERT) },
        save = { _, choices ->
            saved += choices
            held
        },
    )

    @Test
    fun `a change is saved with every other choice, and says where it went`() {
        val viewModel = viewModel()
        assertEquals(90, viewModel.state.value.choices.lowSpo2Alert)

        viewModel.update { it.copy(autoSpo2 = false) }
        assertEquals(HuaweiChoices(autoSpo2 = false, lowSpo2Alert = 90), saved.single())
        assertEquals(HuaweiSettingsSaved.SENT, viewModel.state.value.saved)

        held = false
        viewModel.update { it.copy(lowSpo2Alert = null) }
        assertFalse(viewModel.state.value.choices.autoSpo2)
        assertEquals(HuaweiSettingsSaved.KEPT, viewModel.state.value.saved)
    }
}
