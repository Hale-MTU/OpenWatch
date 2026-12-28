package tech.mmarca.openwatch.devices.huawei

import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import tech.mmarca.openwatch.devices.core.location.PhoneGps
import tech.mmarca.openwatch.devices.core.location.PhoneGpsUse

/** [HuaweiGpsDriver] as the app runs it: the phone's GPS shared by the families ([PhoneGps]), each fix handed to [HuaweiGpsRelay]. */
@Singleton
class HuaweiGpsServiceDriver @Inject constructor(
    private val gps: PhoneGps,
    // A provider: the relay takes this driver.
    private val relay: Provider<HuaweiGpsRelay>,
) : HuaweiGpsDriver {

    private val use = PhoneGpsUse(CHANNEL_ID, R.string.huawei_gps_channel, R.string.huawei_gps_notification, HuaweiLog::log) { fix ->
        relay.get().onFix(HuaweiGpsFix(fix.timeMillis, fix.latitude, fix.longitude, fix.altitude, fix.speed, fix.bearing, fix.accuracy))
    }

    override fun start() = gps.start(use)

    override fun stop() = gps.stop(use)

    private companion object {
        /** Stored by Android with what the wearer set for it: do not change it. */
        const val CHANNEL_ID = "band_workout_gps"
    }
}
