package tech.mmarca.openwatch.devices.wearos

import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.devices.FakeSharedPreferences
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.DeviceIntegration
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.WearLinkConnection
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkToken
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristClient
import tech.mmarca.openwatch.wearlink.WearLinkWristPeer
import tech.mmarca.openwatch.wearlink.WearLinkWristServer

/**
 * Who the phone takes the wrist's requests from, and what it does with them: the gate over a
 * registry, a bond list and the link store, and the requests onto a fake of the shared
 * notification actions, alone and behind the real server over pipes.
 */
class WearOsWristRequestsTest {

    private val registry = FakeDeviceRegistry()
    private val linkStore = WearOsLinkStore(FakeSharedPreferences(), testSeal())
    private val switch = FakeSwitch()
    private val relayed = FakeRelayed()
    private var bonded: List<BondedWatch>? = listOf(BondedWatch(BOND, "Galaxy Watch8 (89FZ)"))
    private var grant = true
    private var phoneHas = true
    private val done = mutableListOf<String>()

    private val watch = registry.addDevice("Galaxy Watch8", SCAN, "Galaxy Watch8 (89FZ) LE", emptySet(), kind = BleDeviceKind.WATCH, integration = DeviceIntegration.WEAROS)
    private val token = linkStore.tokenFor(SCAN, BOND).also { linkStore.setLinkAddress(SCAN, BOND) }

    private val requests = WearOsWristRequests(
        registry,
        switch,
        relayed,
        linkStore,
        bonded = { if (!grant) throw SecurityException("no BLUETOOTH_CONNECT") else bonded },
        dismissOnPhone = { id -> phoneHas.also { if (it) done += "dismiss $id" } },
        performOnPhone = { id, index, reply -> phoneHas.also { if (it) done += "perform $id $index ${reply ?: "-"}" } },
    )

    init {
        switch.on += watch.id
        relayed.sent[watch.id to 42] = listOf(RelayedAction(0, RelayedAction.Kind.REPLY, "Reply"), RelayedAction(1, RelayedAction.Kind.PLAIN, "Mark as read"))
    }

    @Test
    fun `a bonded, registered, enabled Wear OS watch switched on is the one peer, with the token the phone presents to it`() {
        assertEquals(listOf(WearLinkWristPeer(watch.id, token)), requests.peersAt(BOND))
        assertEquals(listOf(WearLinkWristPeer(watch.id, token)), requests.peersAt(BOND.lowercase()))
    }

    @Test
    fun `a device that is not bonded, not the watch, not Wear OS, disabled or switched off is no peer`() {
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(OTHER))
        bonded = listOf(BondedWatch(BOND, "Galaxy Watch8 (89FZ)"), BondedWatch(OTHER, "Headphones"))
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(OTHER))

        switch.on -= watch.id
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(BOND))
        switch.on += watch.id
        registry.updateDevice(watch.id, enabled = false)
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(BOND))
        registry.updateDevice(watch.id, enabled = true, integration = DeviceIntegration.GARMIN)
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(BOND))
    }

    @Test
    fun `Bluetooth off or no grant is no peer, and a watch with no token yet is none either, nor is one made`() {
        bonded = null
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(BOND))
        bonded = listOf(BondedWatch(BOND, "Galaxy Watch8 (89FZ)"))
        grant = false
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt(BOND))
        grant = true

        val fresh = registry.addDevice("Pixel Watch", "11:22:33:44:55:66", "Pixel Watch", emptySet(), kind = BleDeviceKind.WATCH, integration = DeviceIntegration.WEAROS)
        switch.on += fresh.id
        bonded = listOf(BondedWatch("11:22:33:44:55:66", "Pixel Watch"))
        assertEquals(emptyList<WearLinkWristPeer>(), requests.peersAt("11:22:33:44:55:66"))
        assertNull(linkStore.knownTokenFor("11:22:33:44:55:66", "11:22:33:44:55:66"))
    }

    @Test
    fun `a dismissal reaches the phone only for a notification relayed to that watch, and the phone's refusal is gone`() {
        assertEquals(WearLinkWrist.Result.DONE, requests.dismiss(watch.id, 42))
        assertEquals(WearLinkWrist.Result.GONE, requests.dismiss(watch.id, 9))
        assertEquals(WearLinkWrist.Result.GONE, requests.dismiss("another-watch", 42))
        phoneHas = false
        assertEquals(WearLinkWrist.Result.GONE, requests.dismiss(watch.id, 42))

        assertEquals(listOf("dismiss 42"), done)
    }

    @Test
    fun `an action fires by the index the watch was sent, and a reply's index tapped, or one never sent, is a bad request`() {
        assertEquals(WearLinkWrist.Result.DONE, requests.act(watch.id, 42, 1))
        assertEquals(WearLinkWrist.Result.BAD_REQUEST, requests.act(watch.id, 42, 0))
        assertEquals(WearLinkWrist.Result.BAD_REQUEST, requests.act(watch.id, 42, 2))
        assertEquals(WearLinkWrist.Result.GONE, requests.act(watch.id, 9, 1))
        phoneHas = false
        assertEquals(WearLinkWrist.Result.GONE, requests.act(watch.id, 42, 1))

        assertEquals(listOf("perform 42 1 -"), done)
    }

    @Test
    fun `a reply reaches the reply action with its text, and nothing else takes one`() {
        assertEquals(WearLinkWrist.Result.DONE, requests.reply(watch.id, 42, 0, "On my way"))
        assertEquals(WearLinkWrist.Result.BAD_REQUEST, requests.reply(watch.id, 42, 1, "On my way"))
        assertEquals(WearLinkWrist.Result.GONE, requests.reply(watch.id, 9, 0, "On my way"))

        assertEquals(listOf("perform 42 0 On my way"), done)
    }

    @Test
    fun `behind the server, a wrong token is refused before any request, and the right one is served`() {
        val wrong = WearLinkToken.generate()
        assertEquals(WearLinkWristClient.Outcome.UNAUTHORIZED, exchange(BOND, wrong, WearLinkWrist.Request.Dismiss(42)))
        assertEquals(WearLinkWristClient.Outcome.UNAUTHORIZED, exchange(OTHER, token, WearLinkWrist.Request.Dismiss(42)))
        assertEquals(emptyList<String>(), done)

        assertEquals(WearLinkWristClient.Outcome.DONE, exchange(BOND, token, WearLinkWrist.Request.Reply(42, 0, "x".repeat(450))))
        assertEquals(WearLinkWristClient.Outcome.GONE, exchange(BOND, token, WearLinkWrist.Request.Act(9, 1)))
        assertEquals(listOf("perform 42 0 ${"x".repeat(450)}"), done)
    }

    /** One connection from the watch at [address] to the real server over pipes, as the phone's listener would serve it. */
    private fun exchange(address: String, token: String, request: WearLinkWrist.Request): WearLinkWristClient.Outcome {
        val toPhone = PipedOutputStream()
        val toWatch = PipedOutputStream()
        val phoneInput = PipedInputStream(toPhone, BUFFER)
        val watchInput = PipedInputStream(toWatch, BUFFER)
        val closeAll = { listOf(toPhone, toWatch, phoneInput, watchInput).forEach { runCatching { it.close() } } }
        val outcome = AtomicReference<WearLinkWristServer.Outcome>()
        val served = CountDownLatch(1)
        Thread {
            outcome.set(WearLinkWristServer(requests).serve(WearLinkConnection(phoneInput, toWatch, address) { closeAll() }))
            served.countDown()
        }.apply { isDaemon = true }.start()
        val hello = WearLinkProtocol.Hello(WearLinkProtocol.VERSION, emptySet(), token, "Galaxy Watch8 (89FZ)")
        val result = WearLinkWristClient.send(WearLinkConnection(watchInput, toPhone, "phone") { closeAll() }, hello, request)
        served.await(5, TimeUnit.SECONDS)
        return result
    }

    private class FakeSwitch : WearOsNotificationSwitch {
        val on = mutableSetOf<String>()
        override fun isOn(deviceId: String): Boolean = deviceId in on
        override fun setOn(deviceId: String, on: Boolean) {
            if (on) this.on += deviceId else this.on -= deviceId
        }
        override fun switchedOn(): StateFlow<Set<String>> = MutableStateFlow(on.toSet())
    }

    private class FakeRelayed : WearOsRelayedNotifications {
        val sent = mutableMapOf<Pair<String, Int>, List<RelayedAction>>()
        override fun offered(deviceId: String, id: Int): List<RelayedAction>? = sent[deviceId to id]
    }

    private companion object {
        /** The address the watch was added under, from its BLE scan, and its Classic bond's. */
        const val SCAN = "4A:F1:89:49:3C:85"
        const val BOND = "C0:FF:EE:00:00:01"
        const val OTHER = "C0:FF:EE:00:00:02"
        const val BUFFER = 64 * 1024
    }
}
