package tech.mmarca.openwatch.wear

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import java.io.IOException
import tech.mmarca.openwatch.wearlink.WearLinkConnection
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkWatchdog
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristClient

/** Sends one of the wearer's actions to a phone's wrist listener; blocking, off the main thread. A seam, so a test sees the request. */
internal fun interface PhoneDialer {
    /** Says hello to the phone at [phone] with [token] and sends [request]; what came of it. */
    fun send(phone: String, token: String, request: WearLinkWrist.Request): WearLinkWristClient.Outcome
}

/**
 * Over Bluetooth: secure RFCOMM to the phone's [WearLinkProtocol.PHONE_SERVICE_UUID], one request
 * a connection ([WearLinkWristClient]). The dial, the hello and the answer together get
 * [timeoutMillis]; a watchdog closes the socket then, as a Bluetooth socket has no read timeout.
 * Every failure, a missing grant included, is [WearLinkWristClient.Outcome.CLOSED]: the caller
 * counts it and drops the action.
 */
internal class BluetoothPhoneDialer(
    private val adapter: () -> BluetoothAdapter?,
    private val localName: () -> String,
    private val timeoutMillis: Long = TIMEOUT_MILLIS,
) : PhoneDialer {

    @SuppressLint("MissingPermission")
    override fun send(phone: String, token: String, request: WearLinkWrist.Request): WearLinkWristClient.Outcome {
        val adapter = adapter()?.takeIf { it.isEnabled } ?: return WearLinkWristClient.Outcome.CLOSED
        val socket = try {
            adapter.getRemoteDevice(phone).createRfcommSocketToServiceRecord(WearLinkProtocol.PHONE_SERVICE_UUID)
        } catch (_: IOException) {
            return WearLinkWristClient.Outcome.CLOSED
        } catch (_: IllegalArgumentException) {
            return WearLinkWristClient.Outcome.CLOSED
        } catch (_: SecurityException) {
            return WearLinkWristClient.Outcome.CLOSED
        }
        val watchdog = WearLinkWatchdog(timeoutMillis) { runCatching { socket.close() } }
        return try {
            socket.connect()
            val connection = WearLinkConnection(socket.inputStream, socket.outputStream, phone) { runCatching { socket.close() } }
            val hello = WearLinkProtocol.Hello(WearLinkProtocol.VERSION, emptySet(), token, localName())
            WearLinkWristClient.send(connection, hello, request)
        } catch (_: IOException) {
            WearLinkWristClient.Outcome.CLOSED
        } catch (_: SecurityException) {
            WearLinkWristClient.Outcome.CLOSED
        } finally {
            watchdog.cancel()
            runCatching { socket.close() }
        }
    }

    private companion object {
        /** Within the receiver's 10 seconds, with room to finish. */
        const val TIMEOUT_MILLIS = 8_000L
    }
}
