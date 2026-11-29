package tech.mmarca.openwatch.wear.vendor.samsung

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.provider.Settings
import tech.mmarca.openwatch.wear.DebugProtocol
import tech.mmarca.openwatch.wear.sources.BedtimeSignal

/**
 * Samsung's Wear OS keeps bedtime mode in the global setting
 * `setting_bedtime_mode_running_state`, 1 while it runs. Android does not
 * promise a third-party app may read a setting it does not document, so a
 * read that fails, and a watch without the key, answer null and the
 * caller falls back.
 */
internal class SamsungBedtimeSetting(private val context: Context, private val debug: DebugProtocol) : BedtimeSignal {

    override fun read(): Boolean? {
        val setting = runCatching { Settings.Global.getInt(context.contentResolver, KEY, -1) }.getOrDefault(-1)
        return if (setting >= 0) setting == 1 else null
    }

    override fun observe(handler: Handler, onChange: () -> Unit): AutoCloseable {
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = onChange()
        }
        runCatching { context.contentResolver.registerContentObserver(Settings.Global.getUriFor(KEY), false, observer) }
            .onFailure { debug.event("Bedtime", "observe_refused") }
        return AutoCloseable { runCatching { context.contentResolver.unregisterContentObserver(observer) } }
    }

    companion object {
        private const val KEY = "setting_bedtime_mode_running_state"

        /** Whether the watch has the setting at all. */
        fun isPresent(context: Context): Boolean =
            runCatching { Settings.Global.getString(context.contentResolver, KEY) != null }.getOrDefault(false)
    }
}
