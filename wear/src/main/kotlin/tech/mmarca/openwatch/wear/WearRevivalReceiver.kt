package tech.mmarca.openwatch.wear

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings [WearAppService] back when a Bluetooth device connects and the service is not running:
 * after a crash or a kill, Android restarts it from the background and refuses its foreground
 * start, so the recorders stayed off until the app was opened. A Bluetooth broadcast allows that
 * start for a few seconds, and a paired phone connects several times an hour.
 *
 * Exported, unlike [WearBootReceiver]: the broadcast comes from the Bluetooth process, which a
 * receiver that is not exported never hears. Only the system can send the action.
 */
class WearRevivalReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        if (context.wearGraph.host != null) return
        WearAppService.startIfPermitted(context)
    }
}
