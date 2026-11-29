package tech.mmarca.openwatch.devices.wearos

import android.content.Context
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import tech.mmarca.openwatch.data.repository.contract.DeviceStateRepository
import tech.mmarca.openwatch.wearlink.RelayedAction

/**
 * Whether a Wear OS watch shows the phone's notifications: its own switch, off by default, kept
 * per device in `device_state` (key `show_phone_notifications`), so it goes when the watch is
 * removed. The global switch and the apps chosen still apply on top of it. The relay
 * ([WearOsNotificationRelay]) is its one reader and writer.
 */
@Singleton
class WearOsNotificationSwitchStore @Inject constructor(private val state: DeviceStateRepository) {

    fun isOn(deviceId: String): Boolean = state.get(deviceId, KEY)?.toBooleanStrictOrNull() ?: false

    fun set(deviceId: String, on: Boolean) = state.put(deviceId, KEY, on.toString())

    private companion object {
        const val KEY = "show_phone_notifications"
    }
}

/** The per-watch switch for the phone's notifications, as the Wear OS panel reads and turns it. */
interface WearOsNotificationSwitch {
    /** Whether [deviceId]'s switch is on. Reads the stored switch the first time; off the main thread. */
    fun isOn(deviceId: String): Boolean

    /**
     * Turns [deviceId]'s switch on or off. Off drops what waits for that watch and takes down
     * every notification the phone shows there. Writes the stored switch; off the main thread.
     */
    fun setOn(deviceId: String, on: Boolean)

    /**
     * The ids of the Wear OS watches whose switch is on, as they change; whether the watch is
     * still registered and enabled is the reader's to check. The first call reads the stored
     * switches; off the main thread.
     */
    fun switchedOn(): StateFlow<Set<String>>
}

/**
 * What the relay sent each Wear OS watch, for the wrist's way back: the phone acts for a watch only
 * on a notification it shows there, and only by an action it was sent with.
 */
interface WearOsRelayedNotifications {
    /**
     * The actions notification [id] went to the watch [deviceId] with, empty for none; null when
     * the phone does not show [id] there (never sent, taken down, or the watch switched off).
     */
    fun offered(deviceId: String, id: Int): List<RelayedAction>?
}

/**
 * The vendor's own companion apps, which relay the phone's notifications to their watches over
 * Play services: with one installed, a watch may show each notification twice, once from it and
 * once from OpenWatch. Visible through the app manifest's `<queries>` entry for exactly these.
 */
@Singleton
class WearOsVendorCompanions(private val isInstalled: (String) -> Boolean) {

    @Inject
    constructor(@ApplicationContext context: Context) : this({ packageName ->
        try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    })

    /** Whether Galaxy Wearable or the Pixel Watch app (either of its names) is on the phone. */
    fun anyInstalled(): Boolean = PACKAGES.any(isInstalled)

    companion object {
        /** Galaxy Wearable, the Pixel Watch app, and the Wear OS app before it. */
        val PACKAGES: List<String> = listOf(
            "com.samsung.android.app.watchmanager",
            "com.google.android.apps.wear.companion",
            "com.google.android.wearable.app",
        )
    }
}
