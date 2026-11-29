package tech.mmarca.openwatch.devices.wearos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.notifications.NotificationActions
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristHandler
import tech.mmarca.openwatch.wearlink.WearLinkWristPeer

/**
 * What the phone takes from a Wear OS watch on the wrist's way back ([WearLinkWrist]), and from
 * whom. A connection is a watch only when it comes from a bonded device that is a registered,
 * enabled Wear OS watch with its notifications switch on: the one the forward link finds for it
 * ([WearOsBondMatcher], the Classic address its hello last came from first). The hello's token is
 * then checked against the one the phone presents to that watch ([WearOsLinkStore.knownTokenFor]),
 * by the server, in constant time.
 *
 * A request reaches the phone's notification only when the relay shows that notification on that
 * watch, and an action only by an index it was sent there with ([WearOsRelayedNotifications]): an
 * id the phone never relayed to this watch is `gone`, and an action it did not offer, or a reply to
 * one that takes no text, is a bad request. What is left runs through the shared
 * [NotificationActions], whose refusal is `gone` too.
 *
 * Its log lines are counts and outcomes only: never an address, an id, a title or a reply.
 */
@Singleton
class WearOsWristRequests internal constructor(
    private val registry: DeviceRegistry,
    private val switch: WearOsNotificationSwitch,
    private val relayed: WearOsRelayedNotifications,
    private val linkStore: WearOsLinkStore,
    /** The bonded devices, or null while Bluetooth is off. A missing grant throws a `SecurityException`. */
    private val bonded: () -> List<BondedWatch>?,
    /** [NotificationActions.dismiss]. */
    private val dismissOnPhone: (id: Long) -> Boolean,
    /** [NotificationActions.perform]. */
    private val performOnPhone: (id: Long, index: Int, reply: String?) -> Boolean,
) : WearLinkWristHandler {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        registry: DeviceRegistry,
        switch: WearOsNotificationSwitch,
        relayed: WearOsRelayedNotifications,
        linkStore: WearOsLinkStore,
        actions: NotificationActions,
    ) : this(registry, switch, relayed, linkStore, { bondedWatchesOf(context) }, actions::dismiss, actions::perform)

    override fun peersAt(peerAddress: String): List<WearLinkWristPeer> {
        val bonded = try {
            bonded()
        } catch (_: SecurityException) {
            WearOsLog.log("wrist: no Bluetooth grant; a watch refused")
            return emptyList()
        }
        if (bonded == null || bonded.none { it.address.equals(peerAddress, ignoreCase = true) }) return refused()
        val peers = registry.devices
            .filter { it.isWearOs && it.enabled && switch.isOn(it.id) }
            .mapNotNull { device ->
                val bond = WearOsBondMatcher.pick(bonded, device.address, device.bluetoothName, linkAddress = linkStore.linkAddress(device.address))
                    ?.takeIf { it.address.equals(peerAddress, ignoreCase = true) } ?: return@mapNotNull null
                linkStore.knownTokenFor(device.address, bond.address)?.let { WearLinkWristPeer(device.id, it) }
            }
        return peers.ifEmpty { refused() }
    }

    override fun dismiss(peer: String, id: Int): WearLinkWrist.Result {
        if (relayed.offered(peer, id) == null) return gone()
        return done(dismissOnPhone(id.toLong()), "dismissed")
    }

    override fun act(peer: String, id: Int, index: Int): WearLinkWrist.Result {
        val offered = relayed.offered(peer, id) ?: return gone()
        // A reply carries text: tapped as a button it would send the app an empty one.
        val action = offered.firstOrNull { it.index == index }
        if (action == null || action.kind == RelayedAction.Kind.REPLY) return badRequest()
        return done(performOnPhone(id.toLong(), index, null), "an action fired")
    }

    override fun reply(peer: String, id: Int, index: Int, text: String): WearLinkWrist.Result {
        val offered = relayed.offered(peer, id) ?: return gone()
        if (offered.none { it.index == index && it.kind == RelayedAction.Kind.REPLY }) return badRequest()
        return done(performOnPhone(id.toLong(), index, text), "a reply delivered")
    }

    private fun done(done: Boolean, what: String): WearLinkWrist.Result {
        if (!done) return gone()
        WearOsLog.log("wrist: $what")
        return WearLinkWrist.Result.DONE
    }

    private fun gone(): WearLinkWrist.Result {
        WearOsLog.log("wrist: a request for a notification the phone no longer shows on that watch")
        return WearLinkWrist.Result.GONE
    }

    private fun badRequest(): WearLinkWrist.Result {
        WearOsLog.log("wrist: a request for an action the watch was not sent")
        return WearLinkWrist.Result.BAD_REQUEST
    }

    private fun refused(): List<WearLinkWristPeer> {
        WearOsLog.log("wrist: a connection from no switched-on Wear OS watch; refused")
        return emptyList()
    }
}

/** The phone's bonded devices, or null while Bluetooth is off. A missing BLUETOOTH_CONNECT throws. */
@SuppressLint("MissingPermission")
internal fun bondedWatchesOf(context: Context): List<BondedWatch>? {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    if (adapter == null || !adapter.isEnabled) return null
    return adapter.bondedDevices.orEmpty().map { BondedWatch(it.address, it.name) }
}
