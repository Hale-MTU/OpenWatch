package tech.mmarca.openwatch.devices.huawei

/** One stress reading: its span in seconds since 1970, its score (1 to 99) and its level (1 relaxed to 4 high). */
public class HuaweiStressReading(public val startEpochSecond: Long, public val endEpochSecond: Long, public val score: Int, public val level: Int)

/**
 * The band's stress file (`rrisqi_data.bin`): a header (the file's size in eight bytes, a bitmap,
 * the version, all big-endian), and from byte 48 of a version-3 file a record of 66 bytes a
 * reading: its start and end, the algorithm, the score, the level, four flags and twelve
 * figures the score was worked out from, which are not read.
 */
public object HuaweiStressFile {

    public fun readings(file: ByteArray): List<HuaweiStressReading> {
        if (file.size < HEADER) return emptyList()
        val version = ((file[10].toInt() and 0xFF) shl 8) or (file[11].toInt() and 0xFF)
        if (version != SUPPORTED_VERSION) return emptyList()
        val readings = ArrayList<HuaweiStressReading>()
        var at = HEADER
        while (file.size - at >= RECORD) {
            val start = int(file, at).toLong() and 0xFFFFFFFFL
            val end = int(file, at + 4).toLong() and 0xFFFFFFFFL
            val score = file[at + 12].toInt() and 0xFF
            val level = file[at + 13].toInt() and 0xFF
            at += RECORD
            if (start == 0L || end == 0L || score !in 1..99) continue
            readings += HuaweiStressReading(start, end, score, level)
        }
        return readings
    }

    private fun int(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)

    private const val HEADER = 48
    private const val RECORD = 66
    private const val SUPPORTED_VERSION = 3
}
