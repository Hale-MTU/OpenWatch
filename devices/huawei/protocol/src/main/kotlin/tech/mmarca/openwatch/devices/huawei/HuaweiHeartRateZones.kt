package tech.mmarca.openwatch.devices.huawei

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The heart rate zones a band is told: the lowest bpm of each of the five, zone 1 first, the
 * maximum they come from and, where known, the resting rate. With a resting rate they are the
 * band's heart rate reserve zones, else its maximum heart rate zones. The band warns in a
 * workout above [maxBpm].
 */
public class HuaweiZones(public val lowerBpm: List<Int>, public val maxBpm: Int, public val restingBpm: Int?) {
    init {
        require(lowerBpm.size == 5) { "five zones" }
    }
}

/**
 * Telling a band its heart rate zones, as Gadgetbridge does. A band with the "track" ability
 * (expand bit [TRACK_BIT], the GT 4 and the Band 11) takes them over P2P, from the phone module
 * [TRACK_MODULE] to its health app [TRACK_PACKAGE], in a sub-message ([trackMessage]); an older
 * band in a fitness setting, the extended one where it has it ([setting]).
 *
 * Only the upright zones, the ones a run or a walk uses, are sent: OpenWatch has one set of
 * zones. Every bpm is kept under [MAX_VALUE], which the band takes.
 */
public object HuaweiHeartRateZones {
    public const val TRACK_BIT: Int = 0x36
    public const val TRACK_MODULE: String = "hw.unitedevice.track"
    public const val TRACK_PACKAGE: String = "hw.watch.health.p2p"
    public const val TRACK_FINGERPRINT: String = "SystemApp"
    public const val LOCAL_FINGERPRINT: String = "UniteDeviceManagement"

    private const val FITNESS = 0x07
    private const val SIMPLE = 0x13
    private const val EXTENDED = 0x21
    private const val MAX_VALUE = 219

    /** The band's own name for how its zones are worked out. */
    private const val METHOD_MAX = 0
    private const val METHOD_RESERVE = 1

    /** A P2P sub-message's kind: data for the app. Its header is five little-endian ints and padding, 36 bytes. */
    private const val SUB_DATA = 2
    private const val SUB_VERSION = 1
    private const val SUB_HEADER = 36

    /** Whether a band with [capabilities] takes zones over P2P. */
    public fun overTrack(capabilities: HuaweiCapabilities): Boolean = capabilities.expands(TRACK_BIT)

    /** Whether a band with [capabilities] takes zones at all, either way. */
    public fun available(capabilities: HuaweiCapabilities): Boolean =
        overTrack(capabilities) || capabilities.supports(FITNESS, SIMPLE) || capabilities.supports(FITNESS, EXTENDED)

    /** The fitness setting for an older band: its maximum heart rate zones, and the reserve zones where it takes them. */
    public fun setting(zones: HuaweiZones, capabilities: HuaweiCapabilities): HuaweiSetting {
        val extended = capabilities.supports(FITNESS, EXTENDED)
        return HuaweiSetting(FITNESS, if (extended) EXTENDED else SIMPLE, huaweiTlv {
            child(0x81) {
                common(zones, withReserve = extended)
            }
        })
    }

    /** The P2P data for a band with the track ability: a sub-message numbered [messageId] carrying the zones. */
    public fun trackMessage(zones: HuaweiZones, messageId: Int): ByteArray {
        val body = huaweiTlv { common(zones, withReserve = true) }.encode()
        val header = ByteBuffer.allocate(SUB_HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SUB_DATA)
            .putInt(SUB_VERSION)
            .putInt(SUB_HEADER + body.size)
            .putInt(0)
            .putInt(messageId)
        return header.array() + body
    }

    /** The upright zones' fields, the same tags in both forms: maximum heart rate zones always, reserve ones with a resting rate. */
    private fun HuaweiTlvBuilder.common(zones: HuaweiZones, withReserve: Boolean) {
        val max = zones.maxBpm.coerceIn(1, MAX_VALUE)
        val bounds = zones.lowerBpm.map { it.coerceIn(1, MAX_VALUE) }
        val resting = zones.restingBpm?.takeIf { withReserve && it in 1 until max }
        byte(0x08, 1)
        byte(0x09, max)
        byte(0x02, bounds[0])
        byte(0x03, bounds[1])
        byte(0x04, bounds[2])
        byte(0x05, bounds[3])
        byte(0x06, bounds[4])
        byte(0x07, max)
        byte(0x0A, if (resting != null) METHOD_RESERVE else METHOD_MAX)
        byte(0x0B, max)
        if (resting != null) {
            byte(0x0C, resting)
            byte(0x0D, bounds[0])
            byte(0x0E, bounds[1])
            byte(0x0F, bounds[2])
            byte(0x10, bounds[3])
            byte(0x11, bounds[4])
        }
    }
}
