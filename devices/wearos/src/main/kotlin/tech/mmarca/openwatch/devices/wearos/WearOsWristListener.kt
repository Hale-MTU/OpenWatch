package tech.mmarca.openwatch.devices.wearos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import tech.mmarca.openwatch.wearlink.WearLinkConnection
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkWristHandler
import tech.mmarca.openwatch.wearlink.WearLinkWristServer

/**
 * Whether the phone listens for the wrist's actions, which its hello to a watch announces
 * ([WearLinkProtocol.CAP_WRIST_ACTIONS], `nb`). [WearOsWristListener] alone sets it; the node port
 * reads it for every hello. Apart from the listener, so the port does not depend on what the
 * listener depends on (the relay, which depends on the port).
 */
@Singleton
class WearOsWristState @Inject constructor() {
    private val open = MutableStateFlow(false)

    /** True while the listener's server socket is open. */
    val listening: StateFlow<Boolean> = open

    internal fun set(listening: Boolean) {
        open.value = listening
    }
}

/** What opens and closes the wrist's listener; a seam, so the actor's test runs without Bluetooth. */
interface WearOsWristPort {
    /** Opens the listener, unless it is open. Returns at once; the socket opens on its own thread. */
    fun open()

    /** Closes the listener and lets go of its socket. Connections being served end by themselves. */
    fun close()
}

/**
 * The phone's end of the wrist's way back ([tech.mmarca.openwatch.wearlink.WearLinkWrist]): an RFCOMM
 * server on [WearLinkProtocol.PHONE_SERVICE_UUID], secure, so only a bonded device reaches it, that
 * a Wear OS watch dials to dismiss, act on or answer one of the phone's notifications.
 * [WearOsWristListenerActor] opens it while a watch is switched on for notifications and Bluetooth
 * is on, and closes it otherwise. No foreground service: the notification listener being bound
 * keeps the process alive while notifications are relayed.
 *
 * Accepts on a thread of its own and serves each watch on another ([WearLinkWristServer]: two at
 * once, a hello within 5 seconds, 15 seconds idle, two minutes at most). Who may ask, and what, is
 * [WearOsWristRequests]'. When the socket fails it opens again after a pause, three times in a row
 * at most; Bluetooth off or a missing grant leave it closed until the actor opens it again.
 */
@Singleton
class WearOsWristListener internal constructor(
    private val radio: WearOsWristRadio,
    handler: WearLinkWristHandler,
    private val state: WearOsWristState,
    private val retryMillis: Long = RETRY_MILLIS,
) : WearOsWristPort {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        requests: WearOsWristRequests,
        state: WearOsWristState,
    ) : this(AndroidWearOsWristRadio(context), requests, state)

    private val server = WearLinkWristServer(handler)
    private val lock = Any()

    /** Whether the actor wants it open; under [lock]. */
    private var wanted = false

    /** Bumped on every open and close, so a thread that is ending cannot touch its successor's state. */
    private var generation = 0

    /** The open server socket; under [lock]. */
    private var acceptor: WearOsWristRadio.Acceptor? = null

    override fun open() {
        val mine = synchronized(lock) {
            if (wanted) return
            wanted = true
            ++generation
        }
        Thread({ listen(mine) }, "WearOsWristListener").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (!wanted) return
            wanted = false
            generation++
            acceptor?.close()
            acceptor = null
            state.set(false)
        }
    }

    private fun isCurrent(mine: Int): Boolean = synchronized(lock) { wanted && generation == mine }

    private fun listen(mine: Int) {
        var failures = 0
        try {
            while (isCurrent(mine) && failures < MAX_FAILURES) {
                val acceptor = try {
                    // Bluetooth off: the actor opens it again once it is on.
                    radio.listen() ?: return
                } catch (_: IOException) {
                    failures++
                    WearOsLog.log("wrist: the listener could not open; $failures in a row")
                    pause(mine)
                    continue
                }
                if (!adopt(mine, acceptor)) return
                WearOsLog.log("wrist: listening")
                try {
                    while (true) {
                        val client = acceptor.accept() ?: continue
                        failures = 0
                        serveOnThread(client)
                    }
                } catch (_: IOException) {
                    // Closed by close(), or Bluetooth went off, or the socket failed: the loop tells which.
                    if (isCurrent(mine)) failures++
                } finally {
                    release(mine, acceptor)
                }
                pause(mine)
            }
        } catch (_: SecurityException) {
            WearOsLog.log("wrist: no Bluetooth grant; the listener stays closed")
        } finally {
            synchronized(lock) {
                // Given up while still wanted: the next open() starts it again.
                if (wanted && generation == mine) wanted = false
            }
        }
    }

    /** Takes [acceptor] as the open socket, unless the listener was closed meanwhile. */
    private fun adopt(mine: Int, acceptor: WearOsWristRadio.Acceptor): Boolean = synchronized(lock) {
        if (!(wanted && generation == mine)) {
            acceptor.close()
            return false
        }
        this.acceptor = acceptor
        state.set(true)
        true
    }

    private fun release(mine: Int, acceptor: WearOsWristRadio.Acceptor) {
        acceptor.close()
        synchronized(lock) {
            if (generation != mine) return
            this.acceptor = null
            state.set(false)
        }
    }

    private fun pause(mine: Int) {
        if (!isCurrent(mine)) return
        try {
            Thread.sleep(retryMillis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun serveOnThread(connection: WearLinkConnection) {
        Thread({
            val outcome = server.serve(connection)
            WearOsLog.log("wrist: a watch's connection ended, ${outcome.name}")
        }, "WearOsWristListener-watch").apply {
            isDaemon = true
            start()
        }
    }

    private companion object {
        const val RETRY_MILLIS = 5_000L
        const val MAX_FAILURES = 3
    }
}

/** The phone's Bluetooth as the wrist's listener uses it; a seam, so a test serves over pipes. */
internal interface WearOsWristRadio {
    /** An open server socket. */
    interface Acceptor {
        /** The next watch's connection, blocking; null for one that could not be served. Throws once the socket is closed. */
        fun accept(): WearLinkConnection?

        fun close()
    }

    /** Opens the server socket; null while Bluetooth is off. Throws `IOException`, and a `SecurityException` without the grant. */
    fun listen(): Acceptor?
}

private class AndroidWearOsWristRadio(private val context: Context) : WearOsWristRadio {

    @SuppressLint("MissingPermission")
    override fun listen(): WearOsWristRadio.Acceptor? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) return null
        // Secure: an encrypted link to a bonded device only.
        val socket = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, WearLinkProtocol.PHONE_SERVICE_UUID)
        return object : WearOsWristRadio.Acceptor {
            override fun accept(): WearLinkConnection? {
                val client = socket.accept()
                val address = runCatching { client.remoteDevice.address }.getOrNull()
                return try {
                    if (address == null) throw IOException("no address")
                    WearLinkConnection(client.inputStream, client.outputStream, address) { runCatching { client.close() } }
                } catch (_: IOException) {
                    runCatching { client.close() }
                    null
                }
            }

            override fun close() {
                runCatching { socket.close() }
            }
        }
    }

    private companion object {
        const val SERVICE_NAME = "OpenWatchPhone"
    }
}
