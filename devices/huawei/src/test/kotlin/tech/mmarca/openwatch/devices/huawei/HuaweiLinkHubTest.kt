package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.core.pairing.WatchBondResult
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** The link held open to a band: answered while it lasts, used by a sync, dialled again when it drops. */
@OptIn(ExperimentalCoroutinesApi::class)
class HuaweiLinkHubTest {

    private val registry = FakeDeviceRegistry()
    private val store = HuaweiStore(FakeDeviceStateRepository(), testSeal())
    private val radio = FakeHuaweiRadio()
    private val held = HuaweiHeldLinks()
    private val sessions = HuaweiSessions(radio, store, held)

    private suspend fun paired(): BleSensorDevice {
        val onboard = OnboardHuaweiWatchUseCase(
            registry, store, sessions, radio, FakeWatchPairing().apply { bondResult = WatchBondResult.ALREADY_BONDED },
            { Instant.EPOCH }, { ZoneId.of("UTC") }, "Pixel",
        )
        val band = BleDiscoveredDevice("64:79:24:8A:A3:F7", "HUAWEI Band 11-3F7", null, emptySet(), classicServiceUuids = setOf(HuaweiWatches.SERIAL_SERVICE))
        return (onboard(band, "Band") as HuaweiOnboardOutcome.Succeeded).device
    }

    private fun TestScope.hub(): HuaweiLinkHub {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val mainImmediate = dispatcher
            override val io = dispatcher
            override val default = dispatcher
        }
        return HuaweiLinkHub(registry, store, sessions, held, HuaweiBandResponder(registry, store, emptySet()), backgroundScope, dispatchers)
    }

    @Test
    fun `a band added is held, answered and used by a sync, and dialled again after it drops`() = runTest {
        val device = paired()
        val hub = hub()

        hub.start()
        runCurrent()

        val band = radio.sessions.last().first
        assertNotNull(held.linkFor(device.id))
        assertEquals(mapOf(device.id to true), held.connected.value)

        // The band asks about the phone and says its battery changed: both are answered.
        band.push(0x01, 0x10, huaweiTlv { empty(0x02); empty(0x08); empty(0x11) })
        band.push(0x01, 0x27, huaweiTlv { byte(0x01, 64); byte(0x03, 1) })
        runCurrent()
        val answer = band.received.last { it.isOf(0x01, 0x10) }.tlv()
        assertEquals("14", answer.string(0x08))
        assertEquals(0, answer.bytes(0x02)!!.size)
        assertEquals(64, registry.devices.single().batteryPercent)
        assertEquals(true, store.charging(device.id))

        // A sync while the link is held uses it: no second dial.
        val dials = radio.sessions.size
        sessions.open(device, "sync") { link -> HuaweiDeviceConfig(link).battery() }
        assertEquals(dials, radio.sessions.size)

        band.drop()
        runCurrent()
        assertNull(held.linkFor(device.id))
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(dials + 1, radio.sessions.size)
        assertNotNull(held.linkFor(device.id))
    }

    @Test
    fun `a band that refused its key is not dialled again`() = runTest {
        val device = paired()
        radio.tokens.clear()
        val hub = hub()

        hub.start()
        runCurrent()
        val dials = radio.sessions.size
        advanceTimeBy(600_000)
        runCurrent()

        assertTrue(store.isRefused(device.id))
        assertEquals(dials, radio.sessions.size)
        assertNull(held.linkFor(device.id))
    }

    @Test
    fun `a band switched off or removed is let go`() = runTest {
        val device = paired()
        val hub = hub()
        hub.start()
        runCurrent()
        assertNotNull(held.linkFor(device.id))

        registry.removeDevice(device.id)
        runCurrent()

        assertNull(held.linkFor(device.id))
    }
}
