package tech.mmarca.openwatch.devices.fitbit

/** One end of the tracker's UDP exchange: an IPv4 address and a port. */
internal class UdpEnd(val address: ByteArray, val port: Int)

/** A datagram, and between which ends it went. */
internal class UdpDatagram(val from: UdpEnd, val to: UdpEnd, val payload: ByteArray)

/**
 * The IPv4 and UDP a tracker wraps every datagram in. Nothing is routed: the addresses are the
 * tracker's own idea of itself and its phone, and an answer goes back with the two swapped.
 */
internal object IpUdp {

    /** The packet's whole length, as the IPv4 header at [at] in [bytes] states it; null when none is there. */
    fun lengthOf(bytes: ByteArray, at: Int = 0): Int? {
        if (bytes.size - at < IP_HEADER || bytes.u8(at) shr 4 != 4) return null
        val header = (bytes.u8(at) and 0x0F) * 4
        return bytes.u16(at + 2).takeIf { header >= IP_HEADER && it >= header }
    }

    /** The datagram in [packet], or null for one that is not DTLS over UDP. */
    fun parse(packet: ByteArray): UdpDatagram? {
        val length = lengthOf(packet) ?: return null
        val udp = (packet.u8(0) and 0x0F) * 4
        if (length > packet.size || length < udp + UDP_HEADER || packet.u8(9) != UDP) return null
        val end = udp + packet.u16(udp + 4)
        val from = UdpEnd(packet.copyOfRange(12, 16), packet.u16(udp))
        val to = UdpEnd(packet.copyOfRange(16, 20), packet.u16(udp + 2))
        if (end < udp + UDP_HEADER || end > length || (from.port != COAPS && to.port != COAPS)) return null
        return UdpDatagram(from, to, packet.copyOfRange(udp + UDP_HEADER, end))
    }

    /** [datagram] as a packet, the [identification]th of its sender. */
    fun build(datagram: UdpDatagram, identification: Int): ByteArray {
        val udpLength = UDP_HEADER + datagram.payload.size
        val addresses = datagram.from.address + datagram.to.address
        val ip = byteArrayOf(0x45, 0) + u16Bytes(IP_HEADER + udpLength) + u16Bytes(identification) +
            byteArrayOf(0, 0, TIME_TO_LIVE, UDP.toByte(), 0, 0) + addresses
        u16Bytes(checksum(ip)).copyInto(ip, 10)
        val udp = u16Bytes(datagram.from.port) + u16Bytes(datagram.to.port) + u16Bytes(udpLength) + byteArrayOf(0, 0) + datagram.payload
        // Zero would say there is no checksum.
        val sum = checksum(addresses + byteArrayOf(0, UDP.toByte()) + u16Bytes(udpLength) + udp).takeIf { it != 0 } ?: 0xFFFF
        u16Bytes(sum).copyInto(udp, 6)
        return ip + udp
    }

    /** The Internet checksum of [bytes], an odd one out padded with zero. */
    private fun checksum(bytes: ByteArray): Int {
        var sum = 0
        for (at in bytes.indices step 2) sum += (bytes.u8(at) shl 8) or (if (at + 1 < bytes.size) bytes.u8(at + 1) else 0)
        while (sum ushr 16 != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv() and 0xFFFF
    }

    private const val IP_HEADER = 20
    private const val UDP_HEADER = 8
    private const val UDP = 17
    private const val TIME_TO_LIVE: Byte = -1

    /** CoAP over DTLS: the port at one end of everything the tracker sends. */
    private const val COAPS = 5684
}
