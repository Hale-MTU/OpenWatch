package tech.mmarca.openwatch.navigation

import kotlinx.serialization.Serializable

/**
 * One paired device, of any family: a watch or bike computer opens the device screen with its
 * family's panel, the scale its own screen. Titled by the device's name. Declared here, with the
 * screens that read it back; the app's graph holds it.
 */
@Serializable
data class DeviceDetail(val deviceId: String)

/**
 * The phone's notifications on the watch: the switch, the access grant, the apps that send and
 * what is held back, which apply to every watch. Any watch family's panel opens it with its
 * device's id ([deviceId]), which the list beside it marks. Its serial name is the one it had
 * when only the Garmin panel opened it.
 */
@Serializable
data class WatchNotifications(val deviceId: String)
