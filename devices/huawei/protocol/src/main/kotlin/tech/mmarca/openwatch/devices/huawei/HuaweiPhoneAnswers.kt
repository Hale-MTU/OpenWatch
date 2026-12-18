package tech.mmarca.openwatch.devices.huawei

/**
 * What a band asks the phone of its own accord about the phone itself, and the answers the
 * vendor's app would give, as Gadgetbridge gives them: nothing of the phone's own (its maker and
 * model left empty), an Android and an app version the band accepts, and every permission the
 * band asks about refused.
 */
public object HuaweiPhoneAnswers {
    public const val SERVICE: Int = 0x01
    public const val PHONE_INFO: Int = 0x10
    public const val PERMISSION_CHECK: Int = 0x38

    /** Whether [body] is the band only acknowledging an earlier answer. */
    public fun isAcknowledgement(body: HuaweiTlv): Boolean = body.entries.size == 1 && body.int(0x7F) == RESULT_OK

    /** The answer to a phone-info question that named the fields in [asked]. */
    public fun phoneInfo(asked: HuaweiTlv): HuaweiTlv = huaweiTlv {
        for (entry in asked.entries) {
            when (val tag = entry.tag) {
                0x00, 0x0F -> Unit
                // The phone's maker, its model and its OS platform: left empty.
                0x02, 0x04, 0x15 -> empty(tag)
                0x08 -> string(tag, ANDROID_VERSION)
                0x11 -> int(tag, APP_VERSION)
                else -> byte(tag, 0)
            }
        }
    }

    /** The answer to a permission check: the permission asked about, refused. */
    public fun permission(asked: HuaweiTlv): HuaweiTlv = huaweiTlv {
        short(0x01, asked.int(0x01) ?: 0)
        short(0x02, 0)
    }

    private const val RESULT_OK = 0x186A0
    private const val ANDROID_VERSION = "14"

    /** The vendor's app at 16.1.3.320, as the band expects a number. */
    private const val APP_VERSION = 1600103320
}
