package tech.mmarca.openwatch.devices.fitbit

/** One DTLS record: what it carries, under which epoch and number, and its body as it goes on the wire. */
internal class DtlsRecord(val type: Int, val version: Int, val epoch: Int, val number: Long, val body: ByteArray) {

    fun encode(): ByteArray =
        byteArrayOf(type.toByte()) + u16Bytes(version) + u16Bytes(epoch) + bigEndian(number, 6) + u16Bytes(body.size) + body

    companion object {
        const val CHANGE_CIPHER_SPEC = 0x14
        const val ALERT = 0x15
        const val HANDSHAKE = 0x16
        const val APPLICATION_DATA = 0x17
        private const val HEADER = 13

        /** The records of [datagram], up to the first that is cut short. */
        fun parse(datagram: ByteArray): List<DtlsRecord> = buildList {
            var at = 0
            while (at + HEADER <= datagram.size) {
                val end = at + HEADER + datagram.u16(at + 11)
                if (end > datagram.size) break
                add(
                    DtlsRecord(
                        type = datagram.u8(at),
                        version = datagram.u16(at + 1),
                        epoch = datagram.u16(at + 3),
                        number = datagram.u48(at + 5),
                        body = datagram.copyOfRange(at + HEADER, end),
                    ),
                )
                at = end
            }
        }
    }
}

/** One handshake message: its type, its body, and all its [bytes], header too, which the proofs are made over. */
internal class HandshakeMessage(val type: Int, val body: ByteArray, val bytes: ByteArray) {

    /** The identity a ClientKeyExchange names, or null when it holds none. */
    fun identity(): String? {
        if (body.size < 2) return null
        val end = 2 + body.u16(0)
        return if (end <= body.size) body.decodeToString(2, end) else null
    }

    companion object {
        const val CLIENT_HELLO = 0x01
        const val SERVER_HELLO = 0x02
        const val SERVER_HELLO_DONE = 0x0E
        const val CLIENT_KEY_EXCHANGE = 0x10
        const val FINISHED = 0x14
        private const val HEADER = 12

        /** Message [sequence] of its side, whole: none the phone sends is long enough to be cut. */
        fun encode(type: Int, sequence: Int, body: ByteArray): ByteArray {
            val size = bigEndian(body.size.toLong(), 3)
            return byteArrayOf(type.toByte()) + size + u16Bytes(sequence) + ByteArray(3) + size + body
        }

        /** The messages of a record's [body]. One that comes in fragments, which no tracker was seen to send, is left out. */
        fun parse(body: ByteArray): List<HandshakeMessage> = buildList {
            var at = 0
            while (at + HEADER <= body.size) {
                val end = at + HEADER + body.u24(at + 9)
                if (end > body.size) break
                if (body.u24(at + 6) == 0 && body.u24(at + 1) == body.u24(at + 9)) {
                    add(HandshakeMessage(body.u8(at), body.copyOfRange(at + HEADER, end), body.copyOfRange(at, end)))
                }
                at = end
            }
        }
    }
}

/** What the server reads of the tracker's greeting. */
internal class ClientHello(val version: Int, val random: ByteArray, val cipherSuites: Set<Int>) {
    companion object {
        private const val RANDOM_END = 34

        fun parse(body: ByteArray): ClientHello? {
            if (body.size <= RANDOM_END) return null
            // Past the session id and the cookie, each behind its length.
            var at = RANDOM_END + 1 + body.u8(RANDOM_END)
            if (at >= body.size) return null
            at += 1 + body.u8(at)
            if (at + 2 > body.size) return null
            val suites = body.u16(at)
            at += 2
            if (suites % 2 != 0 || at + suites > body.size) return null
            return ClientHello(
                version = body.u16(0),
                random = body.copyOfRange(2, RANDOM_END),
                cipherSuites = (at until at + suites step 2).mapTo(mutableSetOf()) { body.u16(it) },
            )
        }
    }
}
