package tech.mmarca.openwatch.devices.omron

/**
 * What an Omron monitor says of itself in its manufacturer data (company id
 * [OmronGatt.COMPANY_ID]), for the two layouts the secure-session monitors send: a format byte
 * (0x08 or 0x09), then a status byte. Its two low bits count the users a host has registered,
 * bit 2 says the clock was never set or was lost, bit 3 that the monitor is in pairing mode
 * (its display blinks `-P-`).
 */
public data class OmronAdvertisement(
    val registeredUsers: Int,
    val clockInvalid: Boolean,
    val pairingMode: Boolean,
) {
    public companion object {
        private const val FORMAT_FIXED = 0x08
        private const val FORMAT_PER_USER = 0x09

        /** [data] as the scan hands it over, without the company id; null for another layout. */
        public fun parse(data: ByteArray?): OmronAdvertisement? {
            if (data == null || data.size < 2) return null
            val format = data[0].toInt() and 0xFF
            if (format != FORMAT_FIXED && format != FORMAT_PER_USER) return null
            val status = data[1].toInt() and 0xFF
            return OmronAdvertisement(
                registeredUsers = status and 0x03,
                clockInvalid = status and 0x04 != 0,
                pairingMode = status and 0x08 != 0,
            )
        }
    }
}
