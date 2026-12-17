package tech.mmarca.openwatch.wear

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.util.Log
import java.time.ZoneId
import tech.mmarca.openwatch.wear.sources.BedtimeSignal

/**
 * Tells whether the wearer has bedtime mode on, and calls [onChange] on
 * [handler]'s thread when that flips.
 *
 * Where the watch's vendor keeps a switch for the mode an app may read
 * ([signal]), the monitor follows it. Android has none, so without one, or
 * when its read fails, the monitor falls back to Do Not Disturb, which
 * bedtime mode switches on and every app may read. The fallback also counts
 * theater mode and a manual Do Not Disturb as bedtime, so it counts only
 * inside the night window ([BedtimeWindow]): a Do Not Disturb left on by day
 * is not a night. While it is on, a timer at the window's next edge reads
 * the state again.
 */
internal class BedtimeMonitor(
    private val context: Context,
    private val handler: Handler,
    /** The vendor's own switch, asked first at every read; null on a watch without one. */
    private val signal: BedtimeSignal? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val onChange: (Boolean) -> Unit,
) {
    var isBedtime: Boolean = false
        private set

    private var source: String? = null

    /** Whether the fallback reads Do Not Disturb on, inside the window or not. */
    private var doNotDisturb = false

    private var observation: AutoCloseable? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = publish()
    }

    private val edge = Runnable { publish() }

    fun start() {
        observation = signal?.observe(handler) { publish() }
        context.registerReceiver(receiver, IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED), null, handler)
        isBedtime = read()
        scheduleEdge()
        Log.i(TAG, "Bedtime mode ${if (isBedtime) "on" else "off"} (from $source)")
    }

    fun stop() {
        handler.removeCallbacks(edge)
        observation?.close()
        observation = null
        runCatching { context.unregisterReceiver(receiver) }
    }

    private fun publish() {
        val now = read()
        scheduleEdge()
        if (now == isBedtime) return
        isBedtime = now
        Log.i(TAG, "Bedtime mode ${if (now) "on" else "off"} (from $source)")
        onChange(now)
    }

    /** A Do Not Disturb that is on changes meaning at the window's edges; nothing else needs a timer. */
    private fun scheduleEdge() {
        handler.removeCallbacks(edge)
        if (source == DO_NOT_DISTURB && doNotDisturb) handler.postDelayed(edge, BedtimeWindow.millisToNextEdge(clock(), zone()))
    }

    private fun read(): Boolean {
        val switch = signal?.read()
        if (switch != null) {
            source = WATCH_SWITCH
            doNotDisturb = false
            return switch
        }
        source = DO_NOT_DISTURB
        doNotDisturb = context.getSystemService(NotificationManager::class.java)?.isDoNotDisturbOn == true
        return doNotDisturb && BedtimeWindow.contains(clock(), zone())
    }

    private companion object {
        const val TAG = "BedtimeMonitor"
        const val WATCH_SWITCH = "the watch's switch"
        const val DO_NOT_DISTURB = "do not disturb"
    }
}

/** Whether Do Not Disturb holds notifications back now: the wearer's own, bedtime mode's or theater mode's. */
internal val NotificationManager.isDoNotDisturbOn: Boolean
    get() = currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
        currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
