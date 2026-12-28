package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import tech.mmarca.openwatch.devices.core.DeviceLog

/**
 * The family's log. Each line goes to logcat in a debuggable build ([DeviceLog]) and, in every
 * build, to [lines], in memory only: a failed pairing hands its own over for the wearer to copy.
 * A line holds steps, sizes, codes and class names, never a key, a reading, a name or an address.
 */
object FitbitLog {
    private const val CAPACITY = 500

    private class Entry(val number: Long, val at: Instant, val line: String)

    private val debug = DeviceLog("Fitbit")
    private val entries = ArrayDeque<Entry>()
    private var written = 0L
    private val Stamp = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

    fun log(message: String) {
        debug.log(message)
        synchronized(entries) {
            entries.addLast(Entry(++written, Instant.now(), message))
            while (entries.size > CAPACITY) entries.removeFirst()
        }
    }

    /** Where the list stands now: [lines] given it says only what came after. */
    fun mark(): Long = synchronized(entries) { written }

    /** The lines written after [since], oldest first, each with the time it was written in [zone]. */
    fun lines(since: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val format = Stamp.withZone(zone)
        return synchronized(entries) { entries.filter { it.number > since } }.map { "${format.format(it.at)} ${it.line}" }
    }
}
