package tech.mmarca.openwatch.devices.fitbit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice

/** Which scanned devices are the family's, and how one's address is dialled. */
class FitbitTrackersTest {

    private fun found(name: String?, vararg services: String) = BleDiscoveredDevice(
        address = "D3:C7:69:F4:1B:21",
        name = name,
        rssi = -60,
        suggestedCapabilities = emptySet(),
        advertisedServiceUuids = services.toSet(),
    )

    @Test
    fun `the characteristic to confirm to is the one the tracker names`() {
        val named = "ac2f274581824be591e02992e6b40ebb".hexToByteArray()
        assertEquals("ac2f2745-8182-4be5-91e0-2992e6b40ebb", FitbitTrackers.namedBy(named).toString())
        assertNull(FitbitTrackers.namedBy(named.copyOf(15)))
        assertNull(FitbitTrackers.namedBy(ByteArray(0)))
    }

    private fun claimed(device: BleDiscoveredDevice) = FitbitDeviceClassifier().classify(device)?.also {
        assertEquals(FitbitTrackers.INTEGRATION, it.integration)
        assertEquals(BleDeviceKind.WATCH, it.kind)
        // Without a key, its heart rate broadcast is still one to add as a strap.
        assertTrue(it.alsoSensor)
    }

    @Test
    fun `a tracker is claimed by its name or by the service it advertises`() {
        for (name in listOf("Charge 6", "Charge 5", "Inspire 3", "Versa 4", "Sense 2", "Luxe", "Fitbit Charge 6")) {
            assertEquals(name, FitbitTrackers.INTEGRATION, claimed(found(name))?.integration)
        }
        assertEquals(FitbitTrackers.INTEGRATION, claimed(found(null, FitbitTrackers.ADVERTISED_SERVICE))?.integration)
    }

    @Test
    fun `no other device is`() {
        for (name in listOf(null, "", "Charger", "HUAWEI Band 11-1B2", "Galaxy Watch7 (AB12)", "Pixel Watch 3", "JBL Charge", "Sensei", "Venu 3")) {
            assertNull(name, claimed(found(name)))
        }
    }

    @Test
    fun `an address that may be a random one is dialled as one first, where Android can be told`() {
        assertEquals(listOf(true, false), GattFitbitRadio.addressKinds("D3:C7:69:F4:1B:21", sdk = 34))
        assertEquals(listOf(false), GattFitbitRadio.addressKinds("D3:C7:69:F4:1B:21", sdk = 32))
        assertEquals(listOf(false), GattFitbitRadio.addressKinds("3C:C7:69:F4:1B:21", sdk = 34))
    }
}
