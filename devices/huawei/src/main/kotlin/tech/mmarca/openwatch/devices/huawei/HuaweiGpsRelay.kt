package tech.mmarca.openwatch.devices.huawei

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** Starts and stops what reads the phone's location: the GPS foreground service in the app, a fake in a test. */
interface HuaweiGpsDriver {
    fun start()

    fun stop()
}

/**
 * The phone's GPS for a band's workout. When a band whose switch is on ([HuaweiStore.phoneGps])
 * asks for it, the phone's location is read ([HuaweiGpsDriver], a foreground service) and each
 * fix sent to every band that asked, until each says stop or its link drops. Nothing is kept.
 */
@Singleton
class HuaweiGpsRelay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: HuaweiStore,
    private val driver: HuaweiGpsDriver,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val dispatchers: DispatcherProvider,
) : HuaweiBandListener {

    private val log = DeviceLog("Huawei")

    private class Asking(val link: HuaweiLink, val support: HuaweiGpsSupport) {
        @Volatile
        var previous: HuaweiGpsFix? = null
    }

    private val asking = ConcurrentHashMap<String, Asking>()

    /** Whether the band said it takes the phone's GPS. */
    fun available(deviceId: String): Boolean = HuaweiGps.available(store.capabilities(deviceId))

    override fun handles(packet: HuaweiPacket): Boolean = packet.isOf(HuaweiGps.SERVICE, HuaweiGps.STATUS)

    override suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) {
        link.send(HuaweiGps.SERVICE, HuaweiGps.STATUS, HuaweiGps.ok())
        if (!HuaweiGps.asksToStart(packet.tlv())) {
            stopFor(device.id)
            return
        }
        if (!store.phoneGps(device.id) || !permitted()) {
            log.log("gps: the band asks, but the phone's GPS is ${if (permitted()) "off for it" else "not permitted"}")
            return
        }
        val support = HuaweiGps.support(link.request(HuaweiGps.SERVICE, HuaweiGps.PARAMS, HuaweiGps.askParams()).tlv())
        val first = asking.isEmpty()
        asking[device.id] = Asking(link, support)
        log.log("gps: the band's workout asks for the phone's location")
        if (first) driver.start()
    }

    /** Waits out the link, then lets go of the band's ask: a dropped link asks for no more fixes. */
    override suspend fun whileHeld(device: BleSensorDevice, link: HuaweiLink) {
        try {
            awaitCancellation()
        } finally {
            if (asking[device.id]?.link === link) stopFor(device.id)
        }
    }

    /** A fix of the phone's, sent to every band that asked for one. */
    fun onFix(fix: HuaweiGpsFix) {
        if (asking.isEmpty()) {
            driver.stop()
            return
        }
        for ((_, band) in asking) {
            val previous = band.previous
            val moved = previous?.let { metresBetween(it, fix) } ?: 0f
            band.previous = fix
            scope.launch(dispatchers.io) {
                runCatching { band.link.send(HuaweiGps.SERVICE, HuaweiGps.DATA, HuaweiGps.data(fix, previous, moved, band.support)) }
            }
        }
    }

    private fun stopFor(deviceId: String) {
        if (asking.remove(deviceId) != null) log.log("gps: the band's workout no longer asks")
        if (asking.isEmpty()) driver.stop()
    }

    private fun permitted(): Boolean = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val EARTH_RADIUS_METRES = 6_371_000.0

        /** The great-circle distance between two fixes, in metres. */
        fun metresBetween(from: HuaweiGpsFix, to: HuaweiGpsFix): Float {
            val lat1 = Math.toRadians(from.latitude)
            val lat2 = Math.toRadians(to.latitude)
            val dLat = lat2 - lat1
            val dLon = Math.toRadians(to.longitude - from.longitude)
            val a = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
            return (2 * EARTH_RADIUS_METRES * asin(sqrt(a))).toFloat()
        }
    }
}
