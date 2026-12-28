package tech.mmarca.openwatch.devices.fitbit

/* Big-endian numbers, as IP, DTLS and CoAP all write them. */

internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF

internal fun ByteArray.u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)

internal fun ByteArray.u24(at: Int): Int = (u8(at) shl 16) or u16(at + 1)

internal fun ByteArray.u48(at: Int): Long =
    (u16(at).toLong() shl 32) or (u16(at + 2).toLong() shl 16) or u16(at + 4).toLong()

/** The low [size] bytes of [value], the highest first. */
internal fun bigEndian(value: Long, size: Int): ByteArray =
    ByteArray(size) { (value ushr (8 * (size - 1 - it))).toByte() }

internal fun u16Bytes(value: Int): ByteArray = bigEndian(value.toLong(), 2)
