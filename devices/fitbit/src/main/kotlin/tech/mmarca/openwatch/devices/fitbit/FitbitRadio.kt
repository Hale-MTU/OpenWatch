package tech.mmarca.openwatch.devices.fitbit

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.devices.core.RadioLeaseRegistry
import tech.mmarca.openwatch.devices.core.ble.GattLink
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.withRadioLease

/** How the family opens a session's link: under the radio lease, for the length of [body]. A port, so the family is tested without a radio. */
interface FitbitRadio {

    /**
     * Dials [address] holding its radio lease as [owner], makes the link ready for a session
     * (what [FitbitTransport] asks of whoever opens it), runs [body] on it, and closes it
     * however [body] ends.
     */
    suspend fun <T> withTransport(address: String, owner: String, body: suspend (FitbitTransport) -> T): T
}

/** [FitbitRadio] over the shared [GattLink], with the phone's own services up beside it ([FitbitPhoneServices]). */
@Singleton
class GattFitbitRadio @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val leases: RadioLeaseRegistry,
) : FitbitRadio {

    override suspend fun <T> withTransport(address: String, owner: String, body: suspend (FitbitTransport) -> T): T =
        leases.withRadioLease(address, owner) {
            // Unbounded: the binder thread must never wait on the session.
            val incoming = Channel<ByteArray>(Channel.UNLIMITED)
            val phone = FitbitPhoneServices(context, address, FitbitLog::log)
            try {
                phone.open()
                coroutineScope {
                    val beats = launch { phone.stayAlive() }
                    val gatt = dialled(address, incoming)
                    try {
                        val mtu = gatt.requestMtu(DESIRED_MTU)
                        val services = gatt.discoverServices()
                        val service = services.firstOrNull { it.uuid == FitbitTrackers.GATTLINK }
                            ?: throw GattLinkException("no Gattlink service")
                        val write = service.getCharacteristic(FitbitTrackers.GATTLINK_WRITE)
                        val notify = service.getCharacteristic(FitbitTrackers.GATTLINK_NOTIFY)
                        if (write == null || notify == null) throw GattLinkException("a Gattlink characteristic is missing")
                        confirm(gatt, services)
                        gatt.subscribe(notify)
                        FitbitLog.log("link up, mtu $mtu")
                        val dropped = launch {
                            gatt.onDisconnected.first()
                            incoming.close(GattLinkException("link dropped"))
                        }
                        try {
                            body(Link(gatt, write, incoming, maxFrame = mtu - ATT_HEADER, phone))
                        } finally {
                            dropped.cancel()
                        }
                    } finally {
                        gatt.close()
                        beats.cancel()
                    }
                }
            } finally {
                phone.close()
                incoming.close()
            }
        }

    /**
     * Tells the tracker the phone knows its services as they are now, the way its vendor's app does
     * before every session: a zero written to the characteristic that another one names. Without it a
     * Charge 6 left a new connection's Gattlink unanswered, bonded or not. A tracker that has no
     * such characteristic, or refuses it, is asked for a session all the same.
     */
    private suspend fun confirm(gatt: GattLink, services: List<BluetoothGattService>) {
        val service = services.firstOrNull { it.uuid == FitbitTrackers.CONFIRMATION }
        val pointer = service?.getCharacteristic(FitbitTrackers.CONFIRMATION_POINTER)
        if (pointer == null) {
            FitbitLog.log("no services to confirm")
            return
        }
        try {
            services.firstNotNullOfOrNull { it.getCharacteristic(FitbitTrackers.SERVICES_CHANGED) }?.let { gatt.subscribe(it, indicate = true) }
        } catch (_: GattLinkException) {
            FitbitLog.log("changes of services not subscribed to")
        }
        try {
            val named = FitbitTrackers.namedBy(gatt.read(pointer))?.let(service::getCharacteristic)
            if (named != null) gatt.write(named, byteArrayOf(0))
            FitbitLog.log(if (named != null) "services confirmed" else "nothing to confirm the services to")
        } catch (_: GattLinkException) {
            FitbitLog.log("services not confirmed")
        }
    }

    /** A link up to the tracker. An address that may be a random one is dialled as that first, then as a public one. */
    private suspend fun dialled(address: String, incoming: Channel<ByteArray>): GattLink {
        var failure = GattLinkException("not dialled")
        for (random in addressKinds(address)) {
            val gatt = GattLink(
                context = context,
                address = address,
                timeouts = TIMEOUTS,
                log = FitbitLog::log,
                onNotification = { characteristic, value ->
                    if (characteristic.uuid == FitbitTrackers.GATTLINK_NOTIFY) incoming.trySend(value.copyOf())
                },
            )
            var up = false
            try {
                gatt.dial(gatt.peripheral(randomAddress = random))
                up = true
                return gatt
            } catch (error: GattLinkException) {
                FitbitLog.log("no link, dialled at a ${if (random) "random" else "public"} address")
                failure = error
            } finally {
                if (!up) gatt.close()
            }
        }
        throw failure
    }

    private class Link(
        private val gatt: GattLink,
        write: BluetoothGattCharacteristic,
        private val incoming: Channel<ByteArray>,
        override val maxFrame: Int,
        private val phone: FitbitPhoneServices,
    ) : FitbitTransport {
        private val write = write.apply { writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE }

        override suspend fun write(frame: ByteArray) = gatt.write(write, frame)

        override suspend fun read(): ByteArray = incoming.receive()

        override fun rest(resting: Boolean) = phone.rest(resting)

        override val positionAsks: Flow<Boolean> get() = phone.positionAsks

        override fun putPosition(value: ByteArray?, tell: Boolean) = phone.putPosition(value, tell)
    }

    companion object {
        /** What the vendor's app asks for. */
        private const val DESIRED_MTU = 185
        private const val ATT_HEADER = 3

        /** Switching notifications on waits longer than usual: Android may ask the wearer something first. */
        private val TIMEOUTS = GattLink.Timeouts(subscribe = 30.seconds)

        /**
         * Whether to dial [address] as a random one, in the order to try. The two top bits of a
         * random address that stays the same are set; so are those of some public ones, and Android
         * does not say which it is. Before Android 13 it cannot be told either.
         */
        internal fun addressKinds(address: String, sdk: Int = Build.VERSION.SDK_INT): List<Boolean> {
            val first = address.substringBefore(':').toIntOrNull(16) ?: 0
            return if (sdk >= Build.VERSION_CODES.TIRAMISU && first and 0xC0 == 0xC0) listOf(true, false) else listOf(false)
        }
    }
}
