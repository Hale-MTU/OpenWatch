package tech.mmarca.openwatch.devices.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice

class HuaweiDeviceClassifierTest {

    private val classifier = HuaweiDeviceClassifier()

    private fun device(name: String?, classic: Set<String> = emptySet(), advertised: Set<String> = emptySet()) = BleDiscoveredDevice(
        address = "AA:BB:CC:DD:EE:FF",
        name = name,
        rssi = null,
        suggestedCapabilities = emptySet(),
        classicServiceUuids = classic,
        advertisedServiceUuids = advertised,
    )

    @Test
    fun `a band is claimed by its name, its serial channel or its GATT service, as a watch`() {
        for (claimed in listOf(
            device("HUAWEI Band 11-3F7"),
            device("HUAWEI Band 11 Pro-12A"),
            device("huawei watch fit-0AB"),
            device("HONOR Band 6-9C1"),
            device("Something", classic = setOf(HuaweiWatches.SERIAL_SERVICE)),
            device(null, advertised = setOf(HuaweiWatches.GATT_SERVICE)),
        )) {
            val verdict = classifier.classify(claimed)!!
            assertEquals(HuaweiWatches.INTEGRATION, verdict.integration)
            assertEquals(BleDeviceKind.WATCH, verdict.kind)
        }
    }

    @Test
    fun `a watch of another protocol is not claimed`() {
        for (other in listOf("HUAWEI WATCH FIT 2-1A2", "HONOR Band 7-1A2", "HUAWEI Band A2-1A2", "Galaxy Watch8", "vívoactive 5", null)) {
            assertNull(other, classifier.classify(device(other)))
        }
    }
}
