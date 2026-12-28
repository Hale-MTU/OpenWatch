package tech.mmarca.openwatch.devices.fitbit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The layers one by one, where a session does not reach: the published vectors, the checksums, and bytes cut short. */
class FitbitCodecTest {

    /** The IETF TLS working group's vector for the SHA-256 PRF. */
    @Test
    fun `the PRF gives the published output`() {
        val output = DtlsCrypto.prf(
            secret = "9bbe436ba940f017b17652849a71db35".hexToByteArray(),
            label = "test label",
            seed = "a0ba9f936cda311827a6f796ffd5198c".hexToByteArray(),
            size = 100,
        )
        assertEquals(
            "e3f229ba727be17b8d122620557cd453c2aab21d07c3d495329b52d4e61edb5a6b301791e90d35c9c9a46b4e14baf9af" +
                "0fa022f7077def17abfd3797c0564bab4fbc91666e9def9b97fce34f796789baa48082d122ee42c5a72e5a5110fff701" +
                "87347b66",
            output.toHexString(),
        )
    }

    @Test
    fun `a packet's checksums hold, of an even and an odd payload`() {
        val from = UdpEnd(byteArrayOf(169.toByte(), 254.toByte(), 0, 2), 5684)
        val to = UdpEnd(byteArrayOf(169.toByte(), 254.toByte(), 0, 3), 49_152)
        for (size in listOf(0, 7, 8, 131)) {
            val packet = IpUdp.build(UdpDatagram(from, to, ByteArray(size) { (it * 37).toByte() }), 0xFFFE)
            // A sum over bytes that hold their own checksum is all ones.
            assertEquals(0xFFFF, sum(packet.copyOf(20)))
            val pseudoHeader = packet.copyOfRange(12, 20) + byteArrayOf(0, 17) + packet.copyOfRange(24, 26)
            assertEquals(0xFFFF, sum(pseudoHeader + packet.copyOfRange(20, packet.size)))

            val read = checkNotNull(IpUdp.parse(packet))
            assertEquals(5684, read.from.port)
            assertArrayEquals(to.address, read.to.address)
            assertEquals(size, read.payload.size)
        }
    }

    private fun sum(bytes: ByteArray): Int {
        var sum = 0L
        for (at in bytes.indices step 2) sum += (bytes.u8(at) shl 8) + (bytes.getOrNull(at + 1)?.toInt()?.and(0xFF) ?: 0)
        while (sum > 0xFFFF) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.toInt()
    }

    @Test
    fun `a packet of anything but DTLS over UDP is passed over`() {
        val end = UdpEnd(byteArrayOf(10, 0, 0, 1), 5684)
        val packet = IpUdp.build(UdpDatagram(end, end, byteArrayOf(1, 2, 3)), 1)
        assertNull(IpUdp.parse(packet.copyOf(packet.size - 1)))
        assertNull(IpUdp.parse(packet.copyOf().also { it[0] = 0x65 }))
        assertNull(IpUdp.parse(packet.copyOf().also { it[9] = 6 }))
        assertNull(IpUdp.parse(packet.copyOf().also { it[25] = 40 }))
        assertNull(IpUdp.parse(IpUdp.build(UdpDatagram(UdpEnd(end.address, 53), UdpEnd(end.address, 53), byteArrayOf(1)), 1)))
    }

    @Test
    fun `a CoAP message is written and read, its long options passed over`() {
        val request = Coap(Coap.CONFIRMABLE, Coap.GET, 0xBEEF, byteArrayOf(1, 2, 3, 4), "md/606")
        assertEquals("4401beef01020304b26d6403363036", request.encode().toHexString())

        // Uri-Path "a", then option 60 with a value of 14 bytes, then a payload.
        val message = "6245" + "0001" + "aabb" + "b161" + "dd2401" + "00".repeat(14) + "ff" + "cafe"
        val read = checkNotNull(Coap.parse(message.hexToByteArray()))
        assertEquals("/a", read.path)
        assertEquals("2.05", read.codeName)
        assertEquals("cafe", read.payload.toHexString())
        for (size in 0 until 23) if (size !in listOf(6, 8)) assertNull("$size bytes", Coap.parse(message.hexToByteArray().copyOf(size)))
    }

    @Test
    fun `the calories are read, and whether the tracker stands by its heart rate`() {
        fun said(confidence: Int?) = checkNotNull(FitbitLiveActivity.parse(FakeTracker.live(steps = 0, heartRate = 64, calories = 95, confidence = confidence)))
        assertEquals(FitbitLiveActivity(0, null, 64, caloriesToday = 95, isHeartRateSure = true), said(2))
        assertEquals(listOf(false, false, true, true, true), listOf(0, 1, 2, 3, null).map { said(it).isHeartRateSure })
    }

    @Test
    fun `a path segment of 13 bytes and more has its length in a byte of its own`() {
        val request = Coap(Coap.CONFIRMABLE, Coap.GET, 1, ByteArray(0), "aspen/saved_devices")
        val bytes = request.encode()
        assertEquals("40010001" + "b5617370656e" + "0d00" + "saved_devices".encodeToByteArray().toHexString(), bytes.toHexString())
        assertEquals("/aspen/saved_devices", Coap.parse(bytes)?.path)
        val longest = "a".repeat(268)
        assertEquals("/$longest", Coap.parse(Coap(Coap.CONFIRMABLE, Coap.GET, 1, ByteArray(0), longest).encode())?.path)
    }

    @Test
    fun `how the tracker's clock stands is told without the time`() {
        val now = 1_798_300_800L
        fun said(clock: Long?) = checkNotNull(FitbitDeviceInfo.parse(clock?.let { FakeTracker.fields(14 to it.toInt()) } ?: ByteArray(0)))
        fun standing(clock: Long?) = said(clock).clockAgainst(now)
        assertEquals("right", standing(now - 60))
        assertEquals("off by a time zone", standing(now + 3_600 + 40))
        assertEquals("off by a time zone", standing(now - 5 * 3_600 - 1_800))
        assertEquals("off by less than a day", standing(now - 400))
        assertEquals("not set", standing(1_000))
        assertEquals("not told", standing(null))
        assertEquals(listOf(false, false, true, true, true, false), listOf(now - 60, now + 60, now - 61, now + 3_600, 1_000, null).map { said(it).isClockWrong(now) })
    }

    @Test
    fun `no bytes from a tracker break a reader, however they are cut or changed`() {
        val random = java.util.Random(6)
        val packet = IpUdp.build(UdpDatagram(UdpEnd(ByteArray(4), 5684), UdpEnd(ByteArray(4), 1), DtlsRecord(DtlsRecord.HANDSHAKE, 0xFEFD, 0, 0, ByteArray(60)).encode()), 1)
        repeat(20_000) {
            val bytes = if (it % 2 == 0) {
                ByteArray(random.nextInt(90)).also(random::nextBytes)
            } else {
                packet.copyOf(1 + random.nextInt(packet.size)).also { cut -> repeat(3) { cut[random.nextInt(cut.size)] = random.nextInt().toByte() } }
            }
            IpUdp.parse(bytes)
            Coap.parse(bytes)
            ProtobufFields.read(bytes)
            ClientHello.parse(bytes)
            HandshakeMessage.parse(bytes).forEach { message -> message.identity() }
            DtlsRecord.parse(bytes)
            Gattlink().apply { open() }.receive(bytes)
        }
    }
}
