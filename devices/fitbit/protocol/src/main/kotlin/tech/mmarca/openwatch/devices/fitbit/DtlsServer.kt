package tech.mmarca.openwatch.devices.fitbit

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The phone's half of the DTLS 1.2 session a tracker opens: the tracker is the client and names a
 * mobile-data key, the phone the server that must hold it (TLS_PSK_WITH_AES_128_CCM, extended
 * master secret). No certificate, no renegotiation, no cookie round.
 *
 * It does no I/O: [receive] says what each datagram asks for and [seal] wraps a message to send.
 * Called from the coroutine that reads and from whoever sends, so each call holds the lock.
 */
internal class DtlsServer(
    private val keyNumbered: (id: String) -> FitbitKey?,
    private val random: SecureRandom,
    private val epochSeconds: () -> Long,
) {
    sealed interface Event {
        /** [datagram] is to be sent to the tracker. */
        class Send(val datagram: ByteArray) : Event

        /** The session is up, under the key numbered [keyId]. */
        class Established(val keyId: String) : Event

        /** The tracker sent [bytes] in the session. */
        class Message(val bytes: ByteArray) : Event

        /** There will be no session, or no longer one, for [error]; [farewell] tells the tracker so, when there is something to say. */
        class Ended(val error: FitbitException, val farewell: ByteArray? = null) : Event
    }

    /** The key the tracker named, and the message it did so in, byte for byte. */
    private class KeyExchange(val message: ByteArray, val identity: String)

    /** A handshake under way. Both sides' proofs are made over [transcript], what was said so far. */
    private class Handshake(val clientRandom: ByteArray, val serverRandom: ByteArray, val transcript: ByteArray, val answer: ByteArray) {
        var keyExchange: KeyExchange? = null
    }

    private class Session(val keys: DtlsKeys, val version: Int, val lastFlight: ByteArray) {
        /** The number of the next record: the server's proof took the first. */
        var nextRecord = 1L
    }

    private var handshake: Handshake? = null
    private var session: Session? = null

    @Synchronized
    fun reset() {
        handshake = null
        session = null
    }

    @Synchronized
    fun receive(datagram: ByteArray): List<Event> = DtlsRecord.parse(datagram).flatMap { record ->
        when (record.type) {
            DtlsRecord.HANDSHAKE -> if (record.epoch == 0) onHandshake(record) else onProof(record)
            DtlsRecord.APPLICATION_DATA -> listOfNotNull(session?.keys?.client?.open(record)?.let(Event::Message))
            DtlsRecord.ALERT -> onAlert(record)
            // The change of cipher says only what the next record's epoch says too.
            else -> emptyList()
        }
    }

    /** [message] as a datagram of the session. Null when there is none. */
    @Synchronized
    fun seal(message: ByteArray): ByteArray? = session?.let { session ->
        session.keys.server.seal(DtlsRecord.APPLICATION_DATA, session.version, session.nextRecord++, message).encode()
    }

    private fun onHandshake(record: DtlsRecord): List<Event> = HandshakeMessage.parse(record.body).flatMap { message ->
        when (message.type) {
            HandshakeMessage.CLIENT_HELLO -> onHello(record.version, message)
            HandshakeMessage.CLIENT_KEY_EXCHANGE -> {
                message.identity()?.let { handshake?.keyExchange = KeyExchange(message.bytes, it) }
                emptyList()
            }
            else -> emptyList()
        }
    }

    /** The tracker's greeting: answered with the server's, and with the same one when it is said again. */
    private fun onHello(recordVersion: Int, message: HandshakeMessage): List<Event> {
        val hello = ClientHello.parse(message.body) ?: return emptyList()
        handshake?.takeIf { it.clientRandom.contentEquals(hello.random) }?.let { return listOf(Event.Send(it.answer)) }
        if (CIPHER_SUITE !in hello.cipherSuites) {
            return ended(FitbitSessionLostException("the tracker offers no cipher this app has"))
        }
        val serverRandom = bigEndian(epochSeconds(), 4) + bytes(28)
        val body = u16Bytes(hello.version) + serverRandom + byteArrayOf(SESSION_ID_SIZE.toByte()) + bytes(SESSION_ID_SIZE) +
            u16Bytes(CIPHER_SUITE) + byteArrayOf(NO_COMPRESSION) + u16Bytes(EXTENSIONS.size) + EXTENSIONS
        val serverHello = HandshakeMessage.encode(HandshakeMessage.SERVER_HELLO, 0, body)
        val done = HandshakeMessage.encode(HandshakeMessage.SERVER_HELLO_DONE, 1, ByteArray(0))
        val answer = DtlsRecord(DtlsRecord.HANDSHAKE, recordVersion, 0, 0, serverHello).encode() +
            DtlsRecord(DtlsRecord.HANDSHAKE, recordVersion, 0, 1, done).encode()
        session = null
        handshake = Handshake(hello.random, serverRandom, message.bytes + serverHello + done, answer)
        return listOf(Event.Send(answer))
    }

    /** The tracker's proof that it holds the key it named, the first record under that key: checked, and answered with the phone's. */
    private fun onProof(record: DtlsRecord): List<Event> {
        val handshake = handshake
        // Said again once the session is up: the answer to it was lost.
            ?: return listOfNotNull(session?.let { Event.Send(it.lastFlight) })
        val keyExchange = handshake.keyExchange ?: return emptyList()
        val number = FitbitKey.idOf(keyExchange.identity)
        val key = number?.let(keyNumbered) ?: return ended(FitbitNoKeyException(number), unknownIdentity(record.version))
        val transcript = handshake.transcript + keyExchange.message
        val master = DtlsCrypto.masterSecret(key.secret, transcript)
        val keys = DtlsKeys.derive(master, handshake.serverRandom, handshake.clientRandom)
        val expected = DtlsCrypto.verifyData(master, "client finished", transcript)
        // Sealed under another key it does not open; opened, it must stand for all that was said.
        val proof = keys.client.open(record)
            ?.takeIf { MessageDigest.isEqual(HandshakeMessage.parse(it).singleOrNull()?.body, expected) }
            ?: return ended(FitbitKeyRefusedException())
        val answer = HandshakeMessage.encode(HandshakeMessage.FINISHED, 2, DtlsCrypto.verifyData(master, "server finished", transcript + proof))
        val flight = DtlsRecord(DtlsRecord.CHANGE_CIPHER_SPEC, record.version, 0, 2, byteArrayOf(1)).encode() +
            keys.server.seal(DtlsRecord.HANDSHAKE, record.version, 0, answer).encode()
        session = Session(keys, record.version, flight)
        this.handshake = null
        return listOf(Event.Send(flight), Event.Established(key.id))
    }

    /** The tracker's word that it ends the session, or that something in it was wrong; any other warning is passed over. */
    private fun onAlert(record: DtlsRecord): List<Event> {
        val alert = if (record.epoch == 0) record.body else session?.keys?.client?.open(record)
        if (alert == null || alert.size < 2 || (alert.u8(0) != FATAL && alert.u8(1) != CLOSE_NOTIFY)) return emptyList()
        return ended(FitbitSessionLostException("the tracker ended the session, alert ${alert.u8(1)}"))
    }

    private fun ended(error: FitbitException, farewell: ByteArray? = null): List<Event> {
        reset()
        return listOf(Event.Ended(error, farewell))
    }

    private fun unknownIdentity(version: Int): ByteArray =
        DtlsRecord(DtlsRecord.ALERT, version, 0, 2, byteArrayOf(FATAL.toByte(), UNKNOWN_PSK_IDENTITY)).encode()

    private fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)

    private companion object {
        /** TLS_PSK_WITH_AES_128_CCM, the one the tracker offers. */
        const val CIPHER_SUITE = 0xC0A4
        const val SESSION_ID_SIZE = 32
        const val NO_COMPRESSION: Byte = 0

        const val FATAL = 2
        const val CLOSE_NOTIFY = 0
        const val UNKNOWN_PSK_IDENTITY: Byte = 0x73

        /** Secure renegotiation, of which there is none, and the extended master secret. */
        val EXTENSIONS = byteArrayOf(0xFF.toByte(), 0x01, 0x00, 0x01, 0x00, 0x00, 0x17, 0x00, 0x00)
    }
}
