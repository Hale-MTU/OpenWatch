package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.core.pairing.WatchBondResult
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncResult
import tech.mmarca.openwatch.devices.core.sync.SyncFailure
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.domain.model.DeviceIntegration

/** A paired band's sync, against the simulated Band 11. */
class HuaweiSyncTest {

    private val registry = FakeDeviceRegistry()
    private val state = FakeDeviceStateRepository()
    private val store = HuaweiStore(state, testSeal())
    private val radio = FakeHuaweiRadio()
    private val sessions = HuaweiSessions(radio, store)
    private val clock = Instant.parse("2026-12-18T16:00:00Z")
    private val zone = ZoneId.of("Europe/Madrid")
    private val sync = HuaweiSyncService(registry, store, sessions, { clock }, { zone })

    private suspend fun paired(): BleSensorDevice {
        val onboard = OnboardHuaweiWatchUseCase(
            registry, store, sessions, radio, FakeWatchPairing().apply { bondResult = WatchBondResult.ALREADY_BONDED },
            { clock }, { zone }, "Pixel",
        )
        val band = BleDiscoveredDevice(
            address = "64:79:24:8A:A3:F7",
            name = "HUAWEI Band 11-3F7",
            rssi = null,
            suggestedCapabilities = emptySet(),
            classicServiceUuids = setOf(HuaweiWatches.SERIAL_SERVICE),
        )
        return (onboard(band, "Band") as HuaweiOnboardOutcome.Succeeded).device
    }

    @Test
    fun `a sync opens a session under the kept token, sets the clock and reads the battery`() = runTest {
        val device = paired()
        radio.battery = 41

        val result = sync.sync(device)

        assertTrue(result is DeviceSyncResult.Succeeded)
        val updated = registry.devices.single()
        assertEquals(41, updated.batteryPercent)
        assertEquals(clock, updated.lastSyncedAt)
        val band = radio.sessions.last().first
        // No PIN and no pairing: only the session's own exchange.
        assertFalse(band.received.any { it.isOf(0x01, 0x2C) })
        assertTrue(band.received.any { it.isOf(0x01, 0x05) })
        // The software did not change, so the band is not asked again what it can do.
        assertFalse(band.received.any { it.isOf(0x01, 0x02) })
    }

    @Test
    fun `new software on the band has it asked again what it can do`() = runTest {
        val device = paired()
        radio.software = "6.0.0.140(SP7C00M02)"

        sync.sync(device)

        assertTrue(radio.sessions.last().first.received.any { it.isOf(0x01, 0x02) })
        assertEquals("6.0.0.140(SP7C00M02)", store.capabilitiesSoftware(device.id))
    }

    @Test
    fun `a band that was reset asks to be paired again, and is marked so until a session goes through`() = runTest {
        val device = paired()
        radio.tokens.clear()

        val result = sync.sync(device) as DeviceSyncResult.Failed

        assertEquals(SyncFailure.Described(R.string.huawei_sync_pair_again), result.failure)
        assertTrue(store.isRefused(device.id))
        assertEquals(null, registry.devices.single().lastSyncedAt)
    }

    @Test
    fun `a band out of reach is a failure worth another try`() = runTest {
        val device = paired()
        radio.unreachable = true

        val result = sync.sync(device) as DeviceSyncResult.Failed

        assertEquals(SyncFailure.Unreachable, result.failure)
        assertTrue(result.failure.transient)
    }

    @Test
    fun `a band with no key kept is paired again, never dialled`() = runTest {
        val device = paired()
        state.forget(device.id)
        val sessionsBefore = radio.sessions.size

        val result = sync.sync(device) as DeviceSyncResult.Failed

        assertEquals(SyncFailure.Described(R.string.huawei_sync_pair_again), result.failure)
        assertEquals(sessionsBefore, radio.sessions.size)
    }

    @Test
    fun `only the family's own devices are synced here`() = runTest {
        val device = paired()

        assertTrue(sync.canSync(device))
        assertFalse(sync.canSync(device.copy(integration = DeviceIntegration.WEAROS)))
        assertFalse(sync.canSync(device.copy(integration = null)))
    }
}
