package tech.mmarca.openwatch.devices.huawei

/** One entry of a dictionary series: its span in milliseconds since 1970 and its values by their numbers. */
public class HuaweiDictionaryEntry(
    public val startMillis: Long,
    public val endMillis: Long,
    public val modifiedMillis: Long,
    /** Each value the entry holds, a number (from eight bytes of a double) or text. */
    public val numbers: Map<Int, Double>,
    public val texts: Map<Int, String>,
)

/**
 * The band's dictionary series (HRV, emotions, sleep apnea and the like), asked for one class at
 * a time over P2P from the band's file-sync app: entries changed from a time on, a batch at a
 * time, until a batch comes back empty.
 */
public class HuaweiDictionarySync(private val p2p: HuaweiP2P) {

    /** Whether the band's file-sync app listens. */
    public suspend fun available(): Boolean = p2p.ping(PACKAGE) == HuaweiP2P.LISTENING

    /**
     * The entries of [dictionaryClass] from [fromMillis] to [toMillis], every batch, oldest first.
     * Stops at [MAX_BATCHES], or when the band goes silent, with what came.
     */
    public suspend fun entries(dictionaryClass: Int, fromMillis: Long, toMillis: Long): List<HuaweiDictionaryEntry> {
        val all = ArrayList<HuaweiDictionaryEntry>()
        var from = fromMillis
        repeat(MAX_BATCHES) {
            val answer = p2p.request(MODULE, PACKAGE, LOCAL_FINGERPRINT, FINGERPRINT, request(dictionaryClass, from, toMillis)) ?: return all
            val batch = parse(answer, dictionaryClass) ?: return all
            if (batch.isEmpty()) return all
            all += batch
            val last = batch.maxOf { maxOf(it.endMillis, it.modifiedMillis, it.startMillis) }
            if (last + 1 <= from) return all
            from = last + 1
        }
        return all
    }

    public companion object {
        public const val MODULE: String = "hw.unitedevice.datadictionarysync"
        public const val PACKAGE: String = "hw.watch.health.filesync"
        public const val FINGERPRINT: String = "SystemApp"
        public const val LOCAL_FINGERPRINT: String = "UniteDeviceManagement"

        public const val HRV_CLASS: Int = 500044
        public const val HRV_RMSSD: Int = 500044831
        public const val EMOTION_CLASS: Int = 500031
        public const val EMOTION_STATUS: Int = 500031195
        public const val EMOTION_VALENCE: Int = 500031347
        public const val EMOTION_AROUSAL: Int = 500031842
        public const val APNEA_CLASS: Int = 500002
        public const val APNEA_LEVEL: Int = 500002847

        private const val MAX_BATCHES = 100

        /** The request: a type byte (1, tagged values), then the class, the range and a flag the vendor's app sends. */
        internal fun request(dictionaryClass: Int, fromMillis: Long, toMillis: Long): ByteArray = byteArrayOf(1) + huaweiTlv {
            byte(0x01, 1)
            bytes(0x02, minimal(dictionaryClass))
            long(0x05, fromMillis)
            long(0x06, toMillis)
            byte(0x0D, 1)
        }.encode()

        /** The class as few big-endian bytes as hold it. */
        public fun minimal(value: Int): ByteArray {
            if (value in 0..255) return byteArrayOf(value.toByte())
            var bytes = 0
            var rest = value
            while (rest != 0) {
                bytes++
                rest = rest ushr 8
            }
            return ByteArray(bytes) { (value ushr (8 * (bytes - 1 - it))).toByte() }
        }

        /** A batch of [dictionaryClass]: entries in containers, each its span and its values; null for an answer that is not one. */
        internal fun parse(answer: ByteArray, dictionaryClass: Int): List<HuaweiDictionaryEntry>? {
            if (answer.isEmpty() || answer[0].toInt() != 1) return null
            val body = runCatching { HuaweiTlv.parse(answer, 1) }.getOrNull() ?: return null
            if (body.int(0x02) != dictionaryClass) return null
            if (body.int(0x01) != 1) return emptyList()
            return body.children(0x83).flatMap { block ->
                block.children(0x84).mapNotNull { item ->
                    val start = item.long(0x05) ?: return@mapNotNull null
                    val numbers = HashMap<Int, Double>()
                    val texts = HashMap<Int, String>()
                    for (group in item.children(0x87)) {
                        for (value in group.children(0x88)) {
                            val id = value.int(0x09) ?: continue
                            value.bytes(0x0A)?.takeIf { it.size == 8 }?.let { bits ->
                                numbers[id] = java.lang.Double.longBitsToDouble(bits.fold(0L) { n, b -> (n shl 8) or (b.toLong() and 0xFF) })
                            }
                            value.string(0x0B)?.let { texts[id] = it }
                        }
                    }
                    HuaweiDictionaryEntry(start, item.long(0x06) ?: start, item.long(0x0C) ?: 0, numbers, texts)
                }
            }
        }
    }
}
