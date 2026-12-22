package tech.mmarca.openwatch.devices.huawei

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.core.pairing.WatchBondResult
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice

/** Satellite data served to a simulated watch that asks for it, as the vendor's app serves it. */
@OptIn(ExperimentalCoroutinesApi::class)
class HuaweiEphemerisRelayTest {

    private val registry = FakeDeviceRegistry()
    private val store = HuaweiStore(FakeDeviceStateRepository(), testSeal())
    private val radio = FakeHuaweiRadio()
    private val held = HuaweiHeldLinks()
    private val sessions = HuaweiSessions(radio, store, held)
    private val packages = HuaweiEphemerisStore(Files.createTempDirectory("ephemeris").toFile()) { null }
    private val now = 1_766_400_000_000L
    private val rtcm = ByteArray(700) { (it * 7).toByte() }
    private val extra = ByteArray(90) { 1 }

    /** OpenBridge, as installed or not, and what it gives. */
    private var bridgeAnswer: HuaweiBridgeAgnss = HuaweiBridgeAgnss.Missing
    private val bridge = object : HuaweiBridgeSatellites {
        override fun installed() = bridgeAnswer != HuaweiBridgeAgnss.Missing
        override suspend fun agnss() = bridgeAnswer
    }

    /** What the watch was sent of each file, put together from its units, and what it was answered. */
    private val units = ByteArrayOutputStream()
    private var status: Int? = null

    private fun TestScope.dispatchers(): DispatcherProvider {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return object : DispatcherProvider {
            override val main = dispatcher
            override val mainImmediate = dispatcher
            override val io = dispatcher
            override val default = dispatcher
        }
    }

    private suspend fun TestScope.held(): Pair<FakeHuaweiBand, String> {
        radio.configure = { band ->
            band.commands[HuaweiEphemeris.SERVICE to HuaweiEphemeris.CONSULT] = {
                huaweiTlv { child(0x81) { byte(0x04, 30); byte(0x05, 3); string(0x06, EphemerisPackages.AGNSS_TAG) } }
            }
            band.commands[HuaweiEphemeris.SERVICE to HuaweiEphemeris.STATUS] = { asked ->
                status = asked.byte(0x01)
                huaweiTlv { int(0x7F, 100_000) }
            }
            band.rawReceived = { packet -> if (packet.isOf(HuaweiEphemeris.FILES, HuaweiEphemeris.UNIT)) units.write(packet.body, 1, packet.body.size - 1) }
        }
        val onboard = OnboardHuaweiWatchUseCase(
            registry, store, sessions, radio, FakeWatchPairing().apply { bondResult = WatchBondResult.ALREADY_BONDED },
            { Instant.EPOCH }, { ZoneId.of("UTC") }, "Pixel",
        )
        val found = BleDiscoveredDevice("64:79:24:8A:A3:F7", "HUAWEI WATCH GT 4-3F7", null, emptySet(), classicServiceUuids = setOf(HuaweiWatches.SERIAL_SERVICE))
        val device = (onboard(found, "Watch") as HuaweiOnboardOutcome.Succeeded).device
        val relay = HuaweiEphemerisRelay(store, packages, bridge, backgroundScope, dispatchers()) { now }
        backgroundScope.launch {
            val responder = HuaweiBandResponder(registry, store, held, setOf(relay))
            sessions.hold(device, answer = { link -> responder.answer(device, link) }) { link ->
                held.put(device.id, link)
                responder.serve(device, link)
            }
        }
        runCurrent()
        return radio.sessions.last().first to device.id
    }

    private fun FakeHuaweiBand.ask() = push(HuaweiEphemeris.SERVICE, HuaweiEphemeris.OPERATION, huaweiTlv { child(0x81) { byte(0x02, 1); int(0x03, 1_766_400) } })

    private fun FakeHuaweiBand.last(commandId: Int) = received.last { it.isOf(HuaweiEphemeris.FILES, commandId) }.tlv()

    @Test
    fun `a watch switched on is sent each file of the kind it asks for, part by part, as the vendor's app sends them`() = runTest {
        packages.keep(EphemerisPackages.zip(now - 600_000, mapOf("HW_AGNSS_RTCM_33" to rtcm, "HW_PGNSS_EXTRA" to extra)))
        val (band, id) = held()
        store.putSendsEphemeris(id, true)

        band.ask()
        runCurrent()
        assertEquals(100_000, band.received.last { it.isOf(HuaweiEphemeris.SERVICE, HuaweiEphemeris.OPERATION) }.tlv().int(0x7F))
        assertEquals(HuaweiEphemeris.READY, status)
        assertEquals("${EphemerisPackages.AGNSS_TAG} v3", store.ephemerisAsked(id)!!.second)

        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.LIST, huaweiTlv { byte(0x02, 1) })
        runCurrent()
        assertEquals("HW_AGNSS_RTCM_33;HW_PGNSS_EXTRA", band.last(HuaweiEphemeris.LIST).string(0x01))
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.TERMS, huaweiTlv { string(0x01, "1.0"); short(0x03, 256); int(0x04, 512); byte(0x06, 1) })
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.FILE_INFO, huaweiTlv { string(0x01, "HW_AGNSS_RTCM_33") })
        runCurrent()
        assertEquals(700, band.last(HuaweiEphemeris.FILE_INFO).int(0x02))
        assertEquals(HuaweiFrames.crc16(rtcm), band.last(HuaweiEphemeris.FILE_INFO).int(0x03))
        for (offset in listOf(0, 512)) {
            band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.PART, huaweiTlv { string(0x01, "HW_AGNSS_RTCM_33"); int(0x02, offset); int(0x03, 512) })
            runCurrent()
            assertEquals(offset, band.last(HuaweiEphemeris.PART).int(0x03))
        }
        assertArrayEquals(rtcm, units.toByteArray())
        assertTrue(band.last(HuaweiEphemeris.PART).string(0x02)!!.endsWith("HW_AGNSS_RTCM_33"))
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.DONE, huaweiTlv { byte(0x01, 1) })
        runCurrent()
        assertEquals(100_000, band.last(HuaweiEphemeris.DONE).int(0x7F))
    }

    @Test
    fun `a watch switched off, a package too old or of another kind are not sent, and the ask is noted`() = runTest {
        val (band, id) = held()

        band.ask()
        runCurrent()
        assertTrue(band.received.none { it.isOf(HuaweiEphemeris.SERVICE, HuaweiEphemeris.OPERATION) })
        assertEquals(now, store.ephemerisAsked(id)!!.first)

        store.putSendsEphemeris(id, true)
        packages.keep(EphemerisPackages.zip(now - 3 * 3_600_000, mapOf("HW_AGNSS_RTCM_33" to rtcm)))
        band.ask()
        runCurrent()
        assertTrue(band.received.none { it.isOf(HuaweiEphemeris.SERVICE, HuaweiEphemeris.OPERATION) })

        packages.keep(EphemerisPackages.zip(now - 60_000, mapOf("HW_AGNSS_RTCM_33" to rtcm), version = 2))
        band.ask()
        runCurrent()
        assertEquals(HuaweiEphemeris.NONE, status)
    }

    @Test
    fun `with no package kept, the broadcast kind comes from OpenBridge, fresh, and only that kind`() = runTest {
        bridgeAnswer = HuaweiBridgeAgnss.Ready(rtcm, now - 60_000)
        val (band, id) = held()
        store.putSendsEphemeris(id, true)

        band.ask()
        runCurrent()
        assertEquals(HuaweiEphemeris.READY, status)
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.LIST, huaweiTlv { byte(0x02, 1) })
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.TERMS, huaweiTlv { string(0x01, "1.0"); short(0x03, 256); int(0x04, 1_024); byte(0x06, 1) })
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.FILE_INFO, huaweiTlv { string(0x01, "HW_AGNSS_RTCM_33") })
        band.push(HuaweiEphemeris.FILES, HuaweiEphemeris.PART, huaweiTlv { string(0x01, "HW_AGNSS_RTCM_33"); int(0x02, 0); int(0x03, 1_024) })
        runCurrent()
        assertEquals("HW_AGNSS_RTCM_33", band.last(HuaweiEphemeris.LIST).string(0x01))
        assertArrayEquals(rtcm, units.toByteArray())
        assertTrue(packages.bridge.value!!.first is HuaweiBridgeAgnss.Ready)

        // A file older than half an hour, or OpenBridge switched off, gives the watch nothing.
        bridgeAnswer = HuaweiBridgeAgnss.Ready(rtcm, now - 40 * 60_000)
        band.ask()
        runCurrent()
        assertEquals(HuaweiEphemeris.NONE, status)
        status = null
        bridgeAnswer = HuaweiBridgeAgnss.Off
        band.ask()
        runCurrent()
        assertEquals(HuaweiEphemeris.NONE, status)
        assertEquals(HuaweiBridgeAgnss.Off, packages.bridge.value!!.first)
    }
}
