package tech.mmarca.openwatch.devices.fitbit

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.RadioLeaseBusyException
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.core.pairing.WatchBondResult
import tech.mmarca.openwatch.devices.core.pairing.WatchPairingPort
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice

/** Adding a tracker with the key its wearer brings: nothing is registered before the key worked, and each way it does not has its reason. */
class FitbitPairingTest {

    private val registry = FakeDeviceRegistry()
    private val state = FakeDeviceStateRepository()
    private val store = FitbitStore(state, testSeal())
    private var tracker = FakeTracker()
    private val radio = FakeFitbitRadio { tracker }
    private val pairing = FakeWatchPairing()
    private val found = BleDiscoveredDevice(address = "D3:C7:69:F4:1B:21", name = "Charge 6", rssi = -60, suggestedCapabilities = emptySet())
    private val steps = mutableListOf<FitbitOnboardStep>()

    /** How long the tracker took a bond for when Android was asked for one, each time. */
    private val windows = mutableListOf<Int?>()
    private val android = object : WatchPairingPort by pairing {
        override suspend fun bond(address: String): WatchBondResult {
            windows += tracker.bondWindow
            return pairing.bond(address)
        }
    }

    private suspend fun TestScope.onboard(keys: String): FitbitOnboardOutcome =
        OnboardFitbitTrackerUseCase(registry, store, FitbitSessions(radio, store, registry, backgroundScope), radio, android)
            .invoke(found, "My tracker", keys, onStep = steps::add)

    private fun reason(outcome: FitbitOnboardOutcome) = (outcome as FitbitOnboardOutcome.Failed).reason

    @Test
    fun `a tracker whose key is given is added, with that key and what it says of itself`() = runTest {
        val outcome = onboard("MD-0000BEEF-00000000:${"07".repeat(16)}\n${FakeTracker.KEY.encode()}")

        val row = registry.devices.single()
        assertEquals(FitbitOnboardOutcome.Succeeded(row.copy(batteryPercent = null, batteryUpdatedAt = null), associated = true), outcome)
        assertEquals("My tracker", row.displayName)
        assertEquals("Charge 6", row.bluetoothName)
        assertEquals(BleDeviceKind.WATCH, row.kind)
        assertEquals(FitbitTrackers.INTEGRATION, row.integration)
        assertEquals(81, row.batteryPercent)
        assertEquals("70.8.1", store.firmware(row.id))
        assertEquals(FakeTracker.KEY.id, store.key(row.id)?.id)
        assertArrayEquals(FakeTracker.KEY.secret, store.key(row.id)?.secret)
        assertEquals(FitbitOnboardStep.entries, steps)
        assertEquals(listOf("bond:D3:C7:69:F4:1B:21", "associate:D3:C7:69:F4:1B:21"), pairing.calls)
        assertEquals(listOf<Int?>(90), windows)
        assertEquals(RadioLeaseOwner.SYNC, radio.links.single().second)
        assertEquals(0, radio.up)
    }

    @Test
    fun `the key is not kept as it was typed`() = runTest {
        onboard(FakeTracker.KEY.encode())
        val id = registry.devices.single().id
        val secret = FakeTracker.KEY.secret.toHexString()
        assertFalse(state.keys(id).any { secret in state.get(id, it).orEmpty() })
    }

    @Test
    fun `without a key nothing is dialled`() = runTest {
        assertEquals(FitbitOnboardFailure.NO_KEY, reason(onboard("  ")))
        assertEquals(FitbitOnboardFailure.NOT_A_KEY, reason(onboard("MD-1234ABCD-00000000")))
        assertTrue(radio.links.isEmpty())
    }

    @Test
    fun `a pairing that fails says why, and leaves nothing behind`() = runTest {
        assertEquals(FitbitOnboardFailure.OTHER_KEY, reason(onboard("MD-0000BEEF-00000000:${"07".repeat(16)}")))
        tracker = FakeTracker()
        assertEquals(FitbitOnboardFailure.KEY_REFUSED, reason(onboard("MD-1234ABCD-00000000:${"07".repeat(16)}")))
        tracker = FakeTracker().apply { identity = "BOOTSTRAP" }
        assertEquals(FitbitOnboardFailure.NOT_SET_UP, reason(onboard(FakeTracker.KEY.encode())))
        tracker = FakeTracker().apply { speaks = false }
        assertEquals(FitbitOnboardFailure.UNREACHABLE, reason(onboard(FakeTracker.KEY.encode())))
        for ((failure, expected) in listOf(
            GattLinkException("Could not connect") to FitbitOnboardFailure.UNREACHABLE,
            RadioLeaseBusyException("live") to FitbitOnboardFailure.BUSY,
            IllegalStateException() to FitbitOnboardFailure.UNREACHABLE,
        )) {
            radio.failure = failure
            assertEquals(expected, reason(onboard(FakeTracker.KEY.encode())))
        }
        assertTrue(registry.devices.isEmpty())
        // Android is asked for neither a bond nor an association before the key worked.
        assertTrue(pairing.calls.isEmpty())
    }

    @Test
    fun `a tracker Android does not pair with is not added, though its key works`() = runTest {
        for ((bond, expected) in listOf(
            WatchBondResult.REFUSED to FitbitOnboardFailure.BOND_REFUSED,
            WatchBondResult.UNREACHABLE to FitbitOnboardFailure.UNREACHABLE,
        )) {
            pairing.bondResult = bond
            tracker = FakeTracker()
            assertEquals(expected, reason(onboard(FakeTracker.KEY.encode())))
        }
        assertEquals(FitbitOnboardStep.BONDING, steps.last())
        assertTrue(tracker.trusts)
        assertEquals(0, radio.up)
        assertTrue(registry.devices.isEmpty())
    }

    @Test
    fun `a tracker that knows no window for bonds is bonded all the same`() = runTest {
        tracker.knowsBondWindow = false
        assertTrue(onboard(FakeTracker.KEY.encode()) is FitbitOnboardOutcome.Succeeded)
        assertEquals(listOf<Int?>(null), windows)
    }

    @Test
    fun `a tracker that will say nothing of itself is added all the same`() = runTest {
        tracker.deviceInfo = null
        assertTrue(onboard(FakeTracker.KEY.encode()) is FitbitOnboardOutcome.Succeeded)
        assertEquals(null, registry.devices.single().batteryPercent)
    }

    @Test
    fun `a tracker added again keeps its row, and its new key takes the refused one's place`() = runTest {
        onboard(FakeTracker.KEY.encode())
        val row = registry.devices.single()
        store.putRefused(row.id, true)
        val key = FitbitKey("99998888", ByteArray(16) { 5 })
        tracker = FakeTracker(key)

        onboard(key.encode())

        assertEquals(row.id, registry.devices.single().id)
        assertEquals("99998888", store.key(row.id)?.id)
        assertFalse(store.isRefused(row.id))
    }
}
