package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.core.pairing.WatchBondResult
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice

/** A face file checked against the band's screen before it is sent. */
class HuaweiWatchFacesServiceTest {

    private val registry = FakeDeviceRegistry()
    private val store = HuaweiStore(FakeDeviceStateRepository(), testSeal())
    private val faces = mutableListOf(HuaweiWatchFace("1001", "1.0", current = true, factory = true, title = "Classic"))
    private val radio = FakeHuaweiRadio().apply { configure = { it.keepWatchFaces(faces) } }
    private val sessions = HuaweiSessions(radio, store, HuaweiHeldLinks())
    private val service = HuaweiWatchFacesService(registry, sessions, store)

    private suspend fun paired(): String {
        val onboard = OnboardHuaweiWatchUseCase(
            registry, store, sessions, radio, FakeWatchPairing().apply { bondResult = WatchBondResult.ALREADY_BONDED },
            { Instant.EPOCH }, { ZoneId.of("UTC") }, "Pixel",
        )
        val band = BleDiscoveredDevice("64:79:24:8A:A3:F7", "HUAWEI Band 11-3F7", null, emptySet(), classicServiceUuids = setOf(HuaweiWatches.SERIAL_SERVICE))
        return (onboard(band, "Band") as HuaweiOnboardOutcome.Succeeded).device.id
    }

    @Test
    fun `a face for the band's screen is installed, one for another screen or no face at all is not sent`() = runTest {
        val id = paired()
        assertTrue(service.available(id))

        assertEquals(HuaweiFaceInstall.NOT_A_FACE, service.install(id, ByteArray(64)) {})
        assertEquals(HuaweiFaceInstall.WRONG_SCREEN, service.install(id, watchFaceFile("HWHD02", Random(1).nextBytes(500))) {})
        assertEquals(1, service.shelf(id).faces.size)
        assertEquals(HuaweiFaceInstall.INSTALLED, service.install(id, watchFaceFile("HWHD07", Random(2).nextBytes(500))) {})
        assertEquals(listOf("Classic", "Installed"), service.shelf(id).faces.map { it.title })
    }
}
