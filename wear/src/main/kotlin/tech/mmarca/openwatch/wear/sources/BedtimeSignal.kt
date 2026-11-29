package tech.mmarca.openwatch.wear.sources

import android.os.Handler

/**
 * A switch of the watch's own that says bedtime mode runs, where its vendor
 * keeps one an app may read. Android has no such switch: without one the
 * watch's Do Not Disturb stands in (`BedtimeMonitor`).
 */
internal interface BedtimeSignal {
    /** Whether bedtime mode runs now; null when this watch has no such switch, or it cannot be read. */
    fun read(): Boolean?

    /** Calls [onChange] on [handler]'s thread whenever the switch may have flipped, until the result is closed. */
    fun observe(handler: Handler, onChange: () -> Unit): AutoCloseable
}
