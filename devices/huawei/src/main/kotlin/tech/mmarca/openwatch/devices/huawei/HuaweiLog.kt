package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import tech.mmarca.openwatch.devices.core.DeviceLog

/**
 * The family's log. Each line goes to logcat in a debuggable build ([DeviceLog]) and, in every
 * build, to [lines]: what the bands' links, pairings and syncs did, message by message, which a
 * band's screen shows as its sync details and a failed pairing shows too, for the wearer to copy
 * or share. A release build writes no log, so this is what a report of a band can carry.
 *
 * So a line holds counts, codes, states, model and software names and class names, never a
 * reading, a name of the wearer's or the band's, an address or an account; an address that a
 * platform message carries in all the same is masked. Every band's lines are in the one list.
 * In memory only, gone with the process: the newest [CAPACITY] lines.
 */
object HuaweiLog {
    const val CAPACITY: Int = 2_000

    private val debug = DeviceLog("Huawei")
    private val entries = ArrayDeque<Entry>()
    private var written = 0L

    fun log(message: String) {
        debug.log(message)
        val line = Address.replace(message, "[address]")
        synchronized(entries) {
            entries.addLast(Entry(++written, Instant.now(), line))
            while (entries.size > CAPACITY) entries.removeFirst()
        }
    }

    /** Where the list stands now: [lines] given it says only what came after. */
    fun mark(): Long = synchronized(entries) { written }

    /** The lines kept, oldest first, after [since] when given, each with the day and time it was written in [zone]. */
    fun lines(since: Long = 0, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val format = Stamp.withZone(zone)
        return synchronized(entries) { entries.filter { it.number > since } }.map { "${format.format(it.at)} ${it.line}" }
    }

    private class Entry(val number: Long, val at: Instant, val line: String)

    private val Stamp = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val Address = Regex("""(?i)\b[0-9a-f]{2}(?::[0-9a-f]{2}){5}\b""")
}
