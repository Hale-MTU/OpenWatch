package tech.mmarca.openwatch.devices.fitbit

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import tech.mmarca.openwatch.core.crypto.AesCcm

/** The secrets of a pre-shared-key session, as RFC 5246, 4279 and 7627 derive them. */
internal object DtlsCrypto {

    private const val MASTER_SECRET = 48
    private const val VERIFY_DATA = 12

    /** The session's master secret, from the shared [key] and all that was said up to the client's key exchange. */
    fun masterSecret(key: ByteArray, transcript: ByteArray): ByteArray {
        val premaster = u16Bytes(key.size) + ByteArray(key.size) + u16Bytes(key.size) + key
        return prf(premaster, "extended master secret", sha256(transcript), MASTER_SECRET)
    }

    /** One side's proof over [transcript]; [label] says which side's. */
    fun verifyData(master: ByteArray, label: String, transcript: ByteArray): ByteArray =
        prf(master, label, sha256(transcript), VERIFY_DATA)

    fun prf(secret: ByteArray, label: String, seed: ByteArray, size: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }
        val labelled = label.encodeToByteArray() + seed
        var link = labelled
        var output = ByteArray(0)
        while (output.size < size) {
            link = mac.doFinal(link)
            output += mac.doFinal(link + labelled)
        }
        return output.copyOf(size)
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}

/** The two directions' keys: the [client] is the tracker, the [server] the phone. */
internal class DtlsKeys private constructor(val client: RecordKey, val server: RecordKey) {
    companion object {
        private const val KEY = 16
        private const val IV = 4

        fun derive(master: ByteArray, serverRandom: ByteArray, clientRandom: ByteArray): DtlsKeys {
            val block = DtlsCrypto.prf(master, "key expansion", serverRandom + clientRandom, 2 * (KEY + IV))
            return DtlsKeys(
                client = RecordKey(block.copyOfRange(0, KEY), block.copyOfRange(2 * KEY, 2 * KEY + IV)),
                server = RecordKey(block.copyOfRange(KEY, 2 * KEY), block.copyOfRange(2 * KEY + IV, 2 * (KEY + IV))),
            )
        }
    }
}

/** What seals and opens one direction's records: AES-128-CCM, the record's own number in the nonce. */
internal class RecordKey(private val key: ByteArray, private val iv: ByteArray) {

    /** Record [number] of [type] under the session's epoch, carrying [plaintext]. */
    fun seal(type: Int, version: Int, number: Long, plaintext: ByteArray): DtlsRecord {
        val nonce = u16Bytes(EPOCH) + bigEndian(number, 6)
        val sealed = checkNotNull(AesCcm.encrypt(key, iv + nonce, associated(type, version, EPOCH, number, plaintext.size), plaintext, TAG))
        return DtlsRecord(type, version, EPOCH, number, nonce + sealed)
    }

    /** What [record] carries, or null when this key did not seal it. */
    fun open(record: DtlsRecord): ByteArray? {
        val size = record.body.size - NONCE - TAG
        if (record.epoch != EPOCH || size < 0) return null
        return AesCcm.decrypt(
            key = key,
            nonce = iv + record.body.copyOf(NONCE),
            associatedData = associated(record.type, record.version, record.epoch, record.number, size),
            ciphertext = record.body.copyOfRange(NONCE, NONCE + size),
            tag = record.body.copyOfRange(NONCE + size, record.body.size),
        )
    }

    private fun associated(type: Int, version: Int, epoch: Int, number: Long, size: Int): ByteArray =
        u16Bytes(epoch) + bigEndian(number, 6) + byteArrayOf(type.toByte()) + u16Bytes(version) + u16Bytes(size)

    private companion object {
        /** Every record under a session's keys is of the first epoch after the handshake's. */
        const val EPOCH = 1
        const val NONCE = 8
        const val TAG = 16
    }
}
