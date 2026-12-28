package tech.mmarca.openwatch.devices.fitbit

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.devices.core.ble.GattLinkException

/**
 * The GATT services a tracker looks for on the phone it is connected to, as its vendor's app
 * offers them: one for the phone's position, which it asks for by turning that part's notifications
 * on, and one whose value the tracker is notified of every few seconds: how fast the phone would
 * have the link, by which it knows too that the phone's side is alive. Beside them is one the vendor's
 * app does not offer: Bluetooth's own for the time ([FitbitPhoneClock]), on trial, as nothing else is
 * known to set a tracker's clock without that app. They hold nothing else, and no position unless
 * one is put there ([putPosition]): every other answer is zeros. Up for the length of one link, for
 * the tracker at [address]; any other device connected to the phone is refused.
 */
@SuppressLint("MissingPermission")
internal class FitbitPhoneServices(
    private val context: Context,
    private val address: String,
    private val log: (String) -> Unit,
) {
    /** The tracker while it is to be told the phone is alive; null while it is not connected, or asked not to be. */
    private val listener = MutableStateFlow<BluetoothDevice?>(null)

    private val resting = MutableStateFlow(false)

    /** The tracker as it last asked for the phone's position, or stopped. */
    @Volatile
    private var asker: BluetoothDevice? = null

    @Volatile
    private var server: BluetoothGattServer? = null

    @Volatile
    private var added = CompletableDeferred<Boolean>()

    private val clock = FitbitPhoneClock(SystemClock::elapsedRealtime)
    private val time = notifying(TIME)

    /** The tracker while it asks to be told when the phone's time changes. */
    @Volatile
    private var clockWatcher: BluetoothDevice? = null

    private val alive = notifying(PHONE_ALIVE)
    private val position = notifying(POSITION, permissions = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED)

    @Volatile
    private var positionNow: ByteArray? = null

    private val _positionAsks = MutableSharedFlow<Boolean>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Each time the tracker turns the position's notifications on or off, the last time included. */
    val positionAsks: Flow<Boolean> = _positionAsks.asSharedFlow()

    private val callback = object : BluetoothGattServerCallback() {

        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            added.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (device.isTracker()) listener.value = device.takeIf { newState == BluetoothProfile.STATE_CONNECTED }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            if (device.isTracker() && offset == 0 && characteristic.uuid == POSITION) log("the tracker reads the phone's position")
            answer(
                device,
                requestId,
                offset,
                when (characteristic.uuid) {
                    PHONE_STATE -> ByteArray(PHONE_STATE_SIZE)
                    POSITION -> positionNow ?: ByteArray(1)
                    TIME -> clock.time().also { if (device.isTracker()) log("the tracker reads the phone's time") }
                    TIME_ZONE -> clock.timeZone().also { if (device.isTracker()) log("the tracker reads the phone's time zone") }
                    else -> ByteArray(1)
                },
            )
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) =
            answer(device, requestId, offset, if (descriptor.characteristic.uuid == POSITION && isPositionAsked()) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else ByteArray(2))

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (responseNeeded) answer(device, requestId, 0, ByteArray(0))
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (device.isTracker() && descriptor.characteristic.service.uuid == PHONE_GATTLINK) {
                val on = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                log("the tracker turned the phone's notifications ${if (on) "on" else "off"}")
                listener.value = device.takeIf { on }
            }
            if (device.isTracker() && descriptor.characteristic.uuid == TIME) {
                val on = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                log("the tracker ${if (on) "asks" else "no longer asks"} to be told the phone's time")
                clockWatcher = device.takeIf { on }
            }
            if (device.isTracker() && descriptor.characteristic.uuid == POSITION) {
                val asks = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                log(if (asks) "the tracker asks for the phone's position" else "the tracker no longer asks for the phone's position")
                asker = device
                _positionAsks.tryEmit(asks)
            }
            if (responseNeeded) answer(device, requestId, 0, ByteArray(0))
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) = answer(device, requestId, 0, ByteArray(0))
    }

    /** Puts the services up, before the tracker is dialled: it looks for them as soon as it is connected. */
    suspend fun open() {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val opened = manager.openGattServer(context, callback) ?: throw GattLinkException("the phone offers no services")
        server = opened
        // One at a time: Android takes the next only once it says it has the one before.
        for (service in listOf(location(), gattlink())) {
            added = CompletableDeferred()
            val taken = opened.addService(service) && withTimeoutOrNull(ADD) { added.await() } == true
            if (!taken) throw GattLinkException("a service of the phone's was refused")
        }
        // Last, so that the others stay where a tracker that remembers them has them; and a session needs it not.
        added = CompletableDeferred()
        if (!opened.addService(currentTime()) || withTimeoutOrNull(ADD) { added.await() } != true) log("the phone's time is not offered")
    }

    /** Tells the tracker the phone is alive, and the pace it would have, for as long as it is connected. Runs until cancelled. */
    suspend fun stayAlive() {
        combine(listener, resting, ::Pair).collectLatest { (tracker, resting) ->
            if (tracker == null) return@collectLatest
            delay(FIRST_BEAT)
            while (true) {
                notify(tracker, alive, byteArrayOf(if (resting) SLOW else FAST))
                tellTimeIfMoved()
                delay(if (resting) RESTING_BEAT else BEAT)
            }
        }
    }

    private fun tellTimeIfMoved() {
        val why = clock.moved()
        if (why == 0) return
        val watcher = clockWatcher ?: return log("the phone's time changed, and the tracker does not ask to be told")
        log("the phone's time changed, and the tracker is told")
        notify(watcher, time, clock.time(why))
    }

    /** Whether the tracker is told to take the link slowly from now on. */
    fun rest(resting: Boolean) {
        if (this.resting.getAndUpdate { resting } != resting) log("the link goes ${if (resting) "slow" else "fast"}")
    }

    /** What the tracker reads as the phone's position, null for the zeros of an app that gives none; it is notified of it if [tell]. */
    fun putPosition(value: ByteArray?, tell: Boolean) {
        positionNow = value
        // One that goes on with a workout begun before the link dropped may say so without asking again.
        val tracker = asker ?: listener.value
        if (tell && value != null && tracker != null) notify(tracker, position, value)
    }

    private fun isPositionAsked() = _positionAsks.replayCache.lastOrNull() == true

    fun close() {
        listener.value = null
        asker = null
        clockWatcher = null
        positionNow = null
        server?.close()
        server = null
    }

    private fun notify(tracker: BluetoothDevice, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        val server = server ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            server.notifyCharacteristicChanged(tracker, characteristic, false, value)
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = value
            @Suppress("DEPRECATION")
            server.notifyCharacteristicChanged(tracker, characteristic, false)
        }
    }

    private fun answer(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray) {
        val status = if (device.isTracker()) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
        server?.sendResponse(device, requestId, status, offset, value.copyOfRange(offset.coerceAtMost(value.size), value.size))
    }

    private fun BluetoothDevice.isTracker() = address.equals(this@FitbitPhoneServices.address, ignoreCase = true)

    /** Part for part, in its order, as the vendor's app has it, for a tracker that looks at the whole: the position first, then three of older trackers' notifications. */
    private fun location() = BluetoothGattService(LOCATION, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
        addCharacteristic(position)
        addCharacteristic(notifying(locationPart(2), BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED))
        addCharacteristic(
            BluetoothGattCharacteristic(locationPart(1), BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE),
        )
        addCharacteristic(notifying(locationPart(3), BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED))
    }

    private fun gattlink() = BluetoothGattService(PHONE_GATTLINK, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
        addCharacteristic(notifying(PHONE_STATE))
        addCharacteristic(alive)
        addCharacteristic(notifying(PHONE_THIRD))
    }

    private fun currentTime() = BluetoothGattService(CURRENT_TIME, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
        addCharacteristic(time)
        addCharacteristic(BluetoothGattCharacteristic(TIME_ZONE, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
    }

    /** A characteristic the tracker can be notified of, and read unless [properties] say otherwise. */
    private fun notifying(
        uuid: UUID,
        properties: Int = BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        permissions: Int = BluetoothGattCharacteristic.PERMISSION_READ,
    ) = BluetoothGattCharacteristic(uuid, properties, permissions).apply {
        addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        val LOCATION: UUID = locationPart(0)

        /** The location service, 0, and its characteristics, 1 to 4. */
        fun locationPart(number: Int): UUID = UUID.fromString("16bcfd0$number-253f-c348-e831-0db3e334d580")

        /** The phone's position, in the location service. */
        val POSITION: UUID = locationPart(4)

        /** The phone's Gattlink service: what a tracker reads its state from, and is told it is alive by. */
        val PHONE_GATTLINK: UUID = UUID.fromString("abbafc00-e56a-484c-b832-8b17cf6cbfe8")
        val PHONE_STATE: UUID = UUID.fromString("abbafc01-e56a-484c-b832-8b17cf6cbfe8")
        val PHONE_ALIVE: UUID = UUID.fromString("abbafc02-e56a-484c-b832-8b17cf6cbfe8")
        val PHONE_THIRD: UUID = UUID.fromString("abbafc03-e56a-484c-b832-8b17cf6cbfe8")
        const val PHONE_STATE_SIZE = 18

        /** Bluetooth's Current Time Service: the local time, and its zone. */
        val CURRENT_TIME: UUID = UUID.fromString("00001805-0000-1000-8000-00805f9b34fb")
        val TIME: UUID = UUID.fromString("00002a2b-0000-1000-8000-00805f9b34fb")
        val TIME_ZONE: UUID = UUID.fromString("00002a0f-0000-1000-8000-00805f9b34fb")

        val ADD = 5.seconds
        val FIRST_BEAT = 1.seconds
        val BEAT = 5.seconds
        val RESTING_BEAT = 60.seconds

        /** The paces, as the vendor's app has them. */
        const val FAST: Byte = 0
        const val SLOW: Byte = 1
    }
}
