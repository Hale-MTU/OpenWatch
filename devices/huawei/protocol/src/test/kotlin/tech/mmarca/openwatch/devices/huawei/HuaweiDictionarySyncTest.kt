package tech.mmarca.openwatch.devices.huawei

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dictionary class over P2P: pinged, asked batch by batch, every answer acknowledged. */
class HuaweiDictionarySyncTest {

    private val identity = HuaweiIdentity("0123456789ABCDEF0123456789ABCDEF", "FF:FF:FF:12:34:56", "Pixel")

    private suspend fun <T> session(band: FakeHuaweiBand, body: suspend (HuaweiDictionarySync) -> T): T = band.withHuaweiLink { link ->
        HuaweiHandshake(link, identity, band.address, null, true).run()
        body(HuaweiDictionarySync(HuaweiP2P(link)))
    }

    private val hrv = (0 until 5).map { FakeDictionaryEntry(1_000L + it * 100, 1_050L + it * 100, mapOf(HuaweiDictionarySync.HRV_RMSSD to 40.0 + it)) }

    @Test
    fun `every entry comes, batch by batch, until a batch is empty`() = runTest {
        val band = FakeHuaweiBand().apply { answerDictionary(mapOf(HuaweiDictionarySync.HRV_CLASS to hrv)) }

        val entries = session(band) { sync ->
            assertTrue(sync.available())
            sync.entries(HuaweiDictionarySync.HRV_CLASS, 0, 10_000)
        }

        assertEquals(listOf(40.0, 41.0, 42.0, 43.0, 44.0), entries.map { it.numbers[HuaweiDictionarySync.HRV_RMSSD] })
        val requests = band.received.mapNotNull { HuaweiP2P.parse(it.tlv()) }.filter { it.command == HuaweiP2P.DATA }
        assertEquals(4, requests.size)
        // Each request starts just after the newest entry taken: its end or change, not its start.
        assertEquals(listOf(0L, 1_151L, 1_351L, 1_451L), requests.map { HuaweiTlv.parse(it.data!!, 1).long(0x05) })
        assertEquals(HuaweiDictionarySync.MODULE, requests.first().source)
        assertEquals(HuaweiDictionarySync.PACKAGE, requests.first().destination)
        // Each batch the band sent is acknowledged as taken.
        assertEquals(4, band.received.mapNotNull { HuaweiP2P.parse(it.tlv()) }.count { it.command == HuaweiP2P.ACK && it.code == HuaweiP2P.ACCEPTED })
    }

    @Test
    fun `a band whose file-sync app does not listen is not asked`() = runTest {
        val band = FakeHuaweiBand().apply { answerDictionary(emptyMap(), listening = false) }

        assertFalse(session(band) { it.available() })
    }

    @Test
    fun `the class goes as few bytes as hold it`() {
        assertEquals("07A1EC", HuaweiDictionarySync.minimal(500_204).huaweiHex())
        assertEquals("0C", HuaweiDictionarySync.minimal(12).huaweiHex())
    }
}
