package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.wearlink.SecretSeal
import tech.mmarca.openwatch.data.repository.contract.DeviceStateRepository

/**
 * What the family keeps for a tracker, in the device's own state, so it goes with the device when
 * the device is removed: the key it is reached with (sealed), whether it refused it, whether it
 * gives no measurements, whether its clock is wrong, its firmware, its day's counts as last read, whether it is recorded all day, whether it shows
 * notifications, whether the phone lends it its GPS, and whether it shows directions. The keys are stored: do not rename them.
 */
@Singleton
class FitbitStore @Inject constructor(
    private val state: DeviceStateRepository,
    private val seal: SecretSeal,
) {

    /** The tracker's key, or null when none is kept or the one kept can no longer be opened. */
    fun key(deviceId: String): FitbitKey? =
        state.get(deviceId, KEY_KEY)?.let(seal::open)?.let { FitbitKey.parse(it).singleOrNull() }

    /** Keeps [key], sealed where the platform gives a key to seal with. A new key is one the tracker has not refused. */
    fun putKey(deviceId: String, key: FitbitKey) {
        val text = key.encode()
        state.put(deviceId, KEY_KEY, seal.seal(text) ?: text)
        putRefused(deviceId, false)
    }

    /** Whether the tracker refused the key kept for it at its last session. */
    fun isRefused(deviceId: String): Boolean = state.get(deviceId, KEY_REFUSED) != null

    fun putRefused(deviceId: String, refused: Boolean) {
        if (refused != isRefused(deviceId)) state.put(deviceId, KEY_REFUSED, "1".takeIf { refused })
    }

    /** Whether the tracker, asked last for what it measures, refused: it is still to be set up. */
    fun isUnmeasured(deviceId: String): Boolean = state.get(deviceId, KEY_UNMEASURED) != null

    fun putUnmeasured(deviceId: String, unmeasured: Boolean) {
        if (unmeasured != isUnmeasured(deviceId)) state.put(deviceId, KEY_UNMEASURED, "1".takeIf { unmeasured })
    }

    /** Whether the tracker's clock was wrong when it last said what it is ([FitbitDeviceInfo.isClockWrong]). */
    fun isClockWrong(deviceId: String): Boolean = state.get(deviceId, KEY_CLOCK_WRONG) != null

    fun putClockWrong(deviceId: String, wrong: Boolean) {
        if (wrong != isClockWrong(deviceId)) state.put(deviceId, KEY_CLOCK_WRONG, "1".takeIf { wrong })
    }

    fun firmware(deviceId: String): String? = state.get(deviceId, KEY_FIRMWARE)

    fun putFirmware(deviceId: String, firmware: String?) {
        if (firmware != firmware(deviceId)) state.put(deviceId, KEY_FIRMWARE, firmware)
    }

    /** The tracker's counts as the last sync read them; null before the first. */
    fun counters(deviceId: String): FitbitCounters? {
        val parts = state.get(deviceId, KEY_COUNTERS)?.split(';') ?: return null
        val at = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val steps = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return FitbitCounters(Instant.ofEpochMilli(at), steps, parts.getOrNull(2)?.toIntOrNull(), parts.getOrNull(3)?.toIntOrNull())
    }

    fun putCounters(deviceId: String, counters: FitbitCounters) =
        state.put(
            deviceId,
            KEY_COUNTERS,
            "${counters.at.toEpochMilli()};${counters.steps};${counters.distanceMillimetres ?: ""};${counters.calories ?: ""}",
        )

    /** Whether the wearer has the tracker recorded all day ([FitbitRecorder]). */
    fun isRecorded(deviceId: String): Boolean = state.get(deviceId, KEY_RECORDED) != null

    fun putRecorded(deviceId: String, recorded: Boolean) {
        if (recorded != isRecorded(deviceId)) state.put(deviceId, KEY_RECORDED, "1".takeIf { recorded })
    }

    /** Whether the wearer has the phone's notifications shown on the tracker ([FitbitNotificationRelay]). */
    fun showsNotifications(deviceId: String): Boolean = state.get(deviceId, KEY_NOTIFICATIONS) != null

    fun putShowsNotifications(deviceId: String, shown: Boolean) {
        if (shown != showsNotifications(deviceId)) state.put(deviceId, KEY_NOTIFICATIONS, "1".takeIf { shown })
    }

    /** Whether the wearer has the tracker's workouts use the phone's GPS ([FitbitGpsRelay]). */
    fun lendsGps(deviceId: String): Boolean = state.get(deviceId, KEY_GPS) != null

    fun putLendsGps(deviceId: String, lent: Boolean) {
        if (lent != lendsGps(deviceId)) state.put(deviceId, KEY_GPS, "1".takeIf { lent })
    }

    /** Whether the wearer has CoMaps' directions shown on the tracker ([FitbitDirectionsRelay]). */
    fun showsDirections(deviceId: String): Boolean = state.get(deviceId, KEY_DIRECTIONS) != null

    fun putShowsDirections(deviceId: String, shown: Boolean) {
        if (shown != showsDirections(deviceId)) state.put(deviceId, KEY_DIRECTIONS, "1".takeIf { shown })
    }

    private companion object {
        const val KEY_KEY = "fitbit.key"
        const val KEY_REFUSED = "fitbit.refused"
        const val KEY_UNMEASURED = "fitbit.unmeasured"
        const val KEY_CLOCK_WRONG = "fitbit.clock_wrong"
        const val KEY_FIRMWARE = "fitbit.firmware"
        const val KEY_COUNTERS = "fitbit.counters"
        const val KEY_RECORDED = "fitbit.recorded"
        const val KEY_NOTIFICATIONS = "fitbit.notifications"
        const val KEY_GPS = "fitbit.phone_gps"
        const val KEY_DIRECTIONS = "fitbit.directions"
    }
}
