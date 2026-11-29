package tech.mmarca.openwatch.devices.wearos

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * Keeps the wrist's listener ([WearOsWristListener]) open exactly while it can be used: a
 * registered, enabled Wear OS watch has its notifications switch on ([WearOsNotificationSwitch])
 * and the phone's Bluetooth is on. A startup actor, for the process's life, like the phone's
 * activity: it watches the switches, the registry and the Bluetooth state, and opens or closes the
 * listener on each change of what they come to.
 */
@Singleton
class WearOsWristListenerActor internal constructor(
    /** Whether the listener should be open, as it changes; collected on [scope]. */
    private val wanted: () -> Flow<Boolean>,
    private val listener: WearOsWristPort,
    private val scope: CoroutineScope,
) {

    @Inject
    constructor(
        registry: DeviceRegistry,
        switch: WearOsNotificationSwitch,
        bluetooth: WearOsBluetoothState,
        listener: WearOsWristListener,
        @ApplicationScope appScope: CoroutineScope,
        dispatchers: DispatcherProvider,
    ) : this({ listening(registry.devicesFlow, switch.switchedOn(), bluetooth.isOn) }, listener, appScope + dispatchers.io)

    fun start() {
        // The first switchedOn() reads the stored switches: on the actor's I/O scope, not the caller's thread.
        scope.launch {
            wanted().collect { open -> if (open) listener.open() else listener.close() }
        }
    }

    internal companion object {
        /** Open while Bluetooth is on and an enabled Wear OS watch among [devices] is switched on. */
        fun listening(devices: Flow<List<BleSensorDevice>>, switchedOn: Flow<Set<String>>, bluetoothOn: Flow<Boolean>): Flow<Boolean> =
            combine(devices, switchedOn, bluetoothOn) { all, on, bluetooth ->
                bluetooth && all.any { it.isWearOs && it.enabled && it.id in on }
            }.distinctUntilChanged()
    }
}

/** Whether the phone's Bluetooth is on, as it changes: on from `STATE_ON`, off from `STATE_TURNING_OFF`. */
@Singleton
class WearOsBluetoothState @Inject constructor(@ApplicationContext private val context: Context) {

    val isOn: Flow<Boolean> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_ON -> trySend(true)
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> trySend(false)
                }
            }
        }
        // A system broadcast reaches a receiver that is not exported.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        trySend(context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true)
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }.distinctUntilChanged()
}
