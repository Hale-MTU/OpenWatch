package tech.mmarca.openwatch.devices.fitbit

import java.io.ByteArrayOutputStream

/** A protobuf message, written field by field. What is null is left out. */
internal class ProtobufWriter {

    private val out = ByteArrayOutputStream()

    fun number(field: Int, value: Long?) {
        if (value == null) return
        varint(field * 8L)
        varint(value)
    }

    fun fixed32(field: Int, value: Int) {
        varint(field * 8L + 5)
        for (shift in 0 until 32 step 8) out.write(value ushr shift)
    }

    fun bytes(field: Int, value: ByteArray) {
        varint(field * 8L + 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun text(field: Int, value: String?) {
        if (value != null) bytes(field, value.encodeToByteArray())
    }

    fun message(field: Int, build: ProtobufWriter.() -> Unit) = bytes(field, protobuf(build))

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun varint(value: Long) {
        var rest = value
        while (rest and 0x7F.inv() != 0L) {
            out.write((rest.toInt() and 0x7F) or 0x80)
            rest = rest ushr 7
        }
        out.write(rest.toInt())
    }
}

internal fun protobuf(build: ProtobufWriter.() -> Unit): ByteArray = ProtobufWriter().apply(build).toByteArray()
