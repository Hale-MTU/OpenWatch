package tech.mmarca.openwatch.features.monitors.omron

import android.app.Application
import java.time.Instant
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
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.ManufacturerDataFilter
import tech.mmarca.openwatch.devices.core.ble.BleScanState
import tech.mmarca.openwatch.devices.omron.OmronFamily
import tech.mmarca.openwatch.devices.omron.OmronReading
import tech.mmarca.openwatch.devices.omron.OmronReadingScan
import tech.mmarca.openwatch.devices.omron.OmronReadingWatch
import tech.mmarca.openwatch.devices.omron.OmronStore
import tech.mmarca.openwatch.devices.omron.slot
import tech.mmarca.openwatch.navigation.DeviceDetail
import tech.mmarca.openwatch.navigation.routeHandle
import tech.mmarca.openwatch.util.MainDispatcherRule

/** The Omron panel's list: the monitor's memory as kept, newest first, with each reading's flags and why it was not written. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OmronMonitorPanelViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val store = OmronStore(FakeDeviceStateRepository(), testSeal())

    /** What the system was last asked to listen for; the monitor's switch is the watch's to keep. */
    private val scan = object : OmronReadingScan {
        var filters: List<ManufacturerDataFilter> = emptyList()
        override fun listen(filters: List<ManufacturerDataFilter>): BleScanState? {
            this.filters = filters
            return BleScanState.RUNNING.takeIf { filters.isNotEmpty() }
        }
        override fun keepUp(on: Boolean) = Unit
    }
    private val registry = FakeDeviceRegistry()
    private val watch = OmronReadingWatch(registry, store, scan) {}

    private fun model(deviceId: String = "cuff") =
        OmronMonitorPanelViewModel(routeHandle(DeviceDetail(deviceId)), store, watch, mainDispatcherRule.dispatcherProvider)

    private fun reading(state: OmronReading.State, atMillis: Long?, slot: ByteArray) =
        OmronReading(state, atMillis, 3600, slot.toHexString())

    @Test
    fun `the kept readings are listed newest first, each with its flags and what became of it`() {
        store.putReadings(
            "cuff",
            listOf(
                reading(OmronReading.State.BEFORE_PAIRING, 1_797_100_000_000, slot(systolic = 134, diastolic = 88, pulse = 70, number = 4, loose = true)),
                reading(OmronReading.State.TAKEN, 1_797_230_207_000, slot(systolic = 128, diastolic = 82, pulse = 64, number = 6, irregular = true)),
                reading(OmronReading.State.UNDATED, null, slot(systolic = 121, diastolic = 79, pulse = 61, number = 5, movement = true)),
            ),
        )

        val rows = model().readings.value

        assertEquals(listOf(128, 121, 134), rows.map { it.systolicMmHg })
        assertEquals(
            OmronReadingRow(128, 82, 64, Instant.ofEpochMilli(1_797_230_207_000), OmronReading.State.TAKEN, irregularPulse = true, bodyMovement = false, cuffLoose = false),
            rows[0],
        )
        assertEquals(listOf(R.string.omron_flag_irregular_pulse), rows[0].flags())
        assertEquals(listOf(R.string.omron_flag_body_movement), rows[1].flags())
        assertEquals(listOf(R.string.omron_flag_cuff_loose), rows[2].flags())
        assertNull(rows[1].at)
        // Only a reading that was handed on to Health Connect needs no note.
        assertNull(rows[0].state.note())
        assertEquals(R.string.omron_reading_undated, rows[1].state.note())
        assertEquals(R.string.omron_reading_before_pairing, rows[2].state.note())
    }

    @Test
    fun `a sync's readings show once the list is read again, and another monitor's never`() {
        store.putReadings("other", listOf(reading(OmronReading.State.TAKEN, 1L, slot(number = 1))))
        val model = model()
        assertTrue(model.readings.value.isEmpty())

        store.putReadings("cuff", listOf(reading(OmronReading.State.TAKEN, 1L, slot(number = 2))))
        assertTrue(model.readings.value.isEmpty())
        model.refresh()

        assertEquals(1, model.readings.value.size)
    }

    @Test
    fun `the switch stops and starts the listening for the monitor's readings, and is kept`() {
        val cuff = registry.addDevice(
            displayName = "Cuff",
            address = "D3:C7:69:F4:1B:21",
            bluetoothName = "X2+ Connect_D3C769F41B21",
            capabilities = emptySet(),
            wheelCircumferenceMm = null,
            kind = OmronFamily.BLOOD_PRESSURE_MONITOR,
            integration = OmronFamily.INTEGRATION,
        )
        store.putKey(cuff.id, ByteArray(16) { 1 })
        store.putCounter(cuff.id, 4)
        val model = model(cuff.id)
        assertTrue(model.automatic.value)

        model.setAutomatic(false)

        assertFalse(model.automatic.value)
        assertTrue(scan.filters.isEmpty())
        // Kept with the monitor: the screen opened again finds it off.
        assertFalse(model(cuff.id).automatic.value)

        model.setAutomatic(true)
        assertTrue(scan.filters.isNotEmpty())
    }
}
