package tech.mmarca.openwatch.wear.vendor.samsung

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import tech.mmarca.openwatch.wear.sources.SourceFailure

/**
 * Whether the Samsung Health Platform refused this app the last time it
 * answered ([SourceFailure.NOT_PERMITTED]: its Developer Mode is off). The
 * app cannot read Developer Mode itself, so this is the only sign it has; the
 * recording settings show it beside SpO2 and skin temperature.
 *
 * [SamsungHeartRateFeed] sets it on a refusal and clears it when any tracker
 * delivers. It is kept in a file of its own, so a night's refused
 * measurements still show the next morning after a restart. Thread-safe; the
 * first read loads the file, so the first access belongs off the main thread.
 */
internal class SamsungPlatformAccess(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val flow = MutableStateFlow(prefs.getBoolean(KEY_REFUSED, false))

    val refused: StateFlow<Boolean> = flow.asStateFlow()

    /** The platform answered a tracker with its refusal. */
    fun refusedNow() = set(true)

    /** A tracker delivered: the platform serves this app. */
    fun served() = set(false)

    private fun set(value: Boolean) {
        // Every first delivery comes here: write only a change.
        if (flow.getAndUpdate { value } == value) return
        prefs.edit { putBoolean(KEY_REFUSED, value) }
    }

    private companion object {
        const val PREFS = "samsung_platform"
        const val KEY_REFUSED = "refused"
    }
}
