package tech.mmarca.openwatch.devices.wearos

import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.DeviceIntegration
import tech.mmarca.openwatch.wearlink.WearLinkConnection
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkToken
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristClient
import tech.mmarca.openwatch.wearlink.WearLinkWristHandler
import tech.mmarca.openwatch.wearlink.WearLinkWristPeer

/**
 * The phone's listener over a radio of pipes: open, serving a watch, closed, open again, and what
 * its hello announces; and the actor that opens and closes it with the switches and Bluetooth.
 */
class WearOsWristListenerTest {

    private val radio = PipeRadio()
    private val state = WearOsWristState()
    private val token = WearLinkToken.generate()
    private val handler = object : WearLinkWristHandler {
        val dismissed = LinkedBlockingQueue<Int>()
        override fun peersAt(peerAddress: String) = listOf(WearLinkWristPeer("watch", token))
        override fun dismiss(peer: String, id: Int) = WearLinkWrist.Result.DONE.also { dismissed += id }
        override fun act(peer: String, id: Int, index: Int) = WearLinkWrist.Result.GONE
        override fun reply(peer: String, id: Int, index: Int, text: String) = WearLinkWrist.Result.GONE
    }
    private val listener = WearOsWristListener(radio, handler, state, retryMillis = 10)

    @After
    fun closeListener() = listener.close()

    private fun awaitTrue(what: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!what()) {
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.sleep(2)
        }
    }

    @Test
    fun `open, the listener serves a watch's request, and closed it lets go of its socket`() {
        listener.open()
        awaitTrue { state.listening.value }

        assertEquals(WearLinkWristClient.Outcome.DONE, radio.dial(token, WearLinkWrist.Request.Dismiss(42)))
        assertEquals(42, handler.dismissed.poll(5, TimeUnit.SECONDS))

        listener.close()
        assertFalse(state.listening.value)
        awaitTrue { radio.closed.get() == 1 }
        listener.open()
        awaitTrue { state.listening.value }
        assertEquals(2, radio.opened.get())
    }

    @Test
    fun `with Bluetooth off it stays closed, and a later open tries again`() {
        radio.bluetoothOn = false
        listener.open()
        awaitTrue { radio.asked.get() == 1 }
        Thread.sleep(20)
        assertFalse(state.listening.value)

        radio.bluetoothOn = true
        listener.open()
        awaitTrue { state.listening.value }
    }

    @Test
    fun `a socket that fails is opened again after a pause, three times in a row at most`() {
        radio.failures = 5
        listener.open()
        awaitTrue { radio.asked.get() == 3 }
        Thread.sleep(50)
        assertEquals(3, radio.asked.get())
        assertFalse(state.listening.value)

        radio.failures = 1
        listener.open()
        awaitTrue { state.listening.value }
    }

    @Test
    fun `the actor opens the listener while an enabled Wear OS watch is switched on and Bluetooth is on`() = runTest(UnconfinedTestDispatcher()) {
        val registry = FakeDeviceRegistry()
        val watch = registry.addDevice("Galaxy Watch8", "4A:F1:89:49:3C:85", "Galaxy Watch8 (89FZ)", emptySet(), kind = BleDeviceKind.WATCH, integration = DeviceIntegration.WEAROS)
        val garmin = registry.addDevice("Forerunner", "11:22:33:44:55:66", "Forerunner 265", emptySet(), kind = BleDeviceKind.WATCH, integration = DeviceIntegration.GARMIN)
        val switchedOn = MutableStateFlow<Set<String>>(emptySet())
        val bluetooth = MutableStateFlow(true)
        val port = RecordingPort()
        WearOsWristListenerActor(
            { WearOsWristListenerActor.listening(registry.devicesFlow, switchedOn, bluetooth) },
            port,
            backgroundScope,
        ).start()

        switchedOn.value = setOf(garmin.id)
        switchedOn.value = setOf(watch.id)
        bluetooth.value = false
        bluetooth.value = true
        registry.updateDevice(watch.id, enabled = false)
        registry.updateDevice(watch.id, enabled = true)
        switchedOn.value = emptySet()

        assertEquals(listOf("close", "open", "close", "open", "close", "open", "close"), port.calls)
    }

    private class RecordingPort : WearOsWristPort {
        val calls = mutableListOf<String>()
        override fun open() {
            calls += "open"
        }
        override fun close() {
            calls += "close"
        }
    }

    /** A radio whose server socket takes connections a test dials over pipes. */
    private inner class PipeRadio : WearOsWristRadio {
        @Volatile
        var bluetoothOn = true

        /** How many of the next opens fail. */
        @Volatile
        var failures = 0
        val asked = AtomicInteger()
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        private val incoming = LinkedBlockingQueue<WearLinkConnection>()

        override fun listen(): WearOsWristRadio.Acceptor? {
            asked.incrementAndGet()
            if (!bluetoothOn) return null
            if (failures > 0) {
                failures--
                throw IOException("the socket failed")
            }
            opened.incrementAndGet()
            return object : WearOsWristRadio.Acceptor {
                @Volatile
                private var open = true

                override fun accept(): WearLinkConnection? {
                    while (open) incoming.poll(5, TimeUnit.MILLISECONDS)?.let { return it }
                    throw IOException("closed")
                }

                override fun close() {
                    if (open) closed.incrementAndGet()
                    open = false
                }
            }
        }

        /** Dials the listener as the watch does, and sends [request]. */
        fun dial(token: String, request: WearLinkWrist.Request): WearLinkWristClient.Outcome {
            val toPhone = PipedOutputStream()
            val toWatch = PipedOutputStream()
            val phoneInput = PipedInputStream(toPhone, BUFFER)
            val watchInput = PipedInputStream(toWatch, BUFFER)
            val closeAll = { listOf(toPhone, toWatch, phoneInput, watchInput).forEach { runCatching { it.close() } } }
            incoming += WearLinkConnection(phoneInput, toWatch, "C0:FF:EE:00:00:01") { closeAll() }
            val hello = WearLinkProtocol.Hello(WearLinkProtocol.VERSION, emptySet(), token, "Galaxy Watch8 (89FZ)")
            return WearLinkWristClient.send(WearLinkConnection(watchInput, toPhone, "phone") { closeAll() }, hello, request)
        }
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
