package tech.mmarca.openwatch.wearlink

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64

/**
 * What a watch is, as it says itself: `GET_HW`, asked by the phone so a
 * wearer can send it with a report of a watch the app does not know. Only a
 * watch that announces [WearLinkProtocol.CAP_HARDWARE] (`hw`) is asked;
 * added without a version bump. The reply is one line per item and an
 * `END <count> <more>`, as `GET_PREF`'s:
 *
 * - `HW D <sdk> <appVersionCode> <profile> <manufacturer> <model> <device> <appVersionName>`:
 *   the watch and the app on it; `<profile>` names how the recorders batch.
 * - `HW S <type> <wake> <fifoReserved> <fifoMax> <minDelayUs> <maxDelayUs> <mode> <version> <name> <vendor>`:
 *   one sensor, in the watch's own order, which is a fact too: of several of
 *   one type the platform's default is the first.
 * - `HW R <recorder> <type> <wake> <samplingUs> <latencyUs>`: a sensor a
 *   recorder holds registered now, and how.
 * - `HW F <key> <value>`: what of its vendor's the watch has, a flag or a
 *   version.
 *
 * It is structure, not data: what the watch is built of and how the app
 * listens to it. It carries no reading, no time, no setting, no grant, and
 * nothing that names the wearer or this one watch (no Bluetooth name or
 * address, no serial, no store id).
 *
 * A token (`<type>`, `<profile>`, `<recorder>`, `<key>`) is letters, digits,
 * `.`, `_` and `-`; any other character is sent as `_`. Text (`<manufacturer>`,
 * `<model>`, `<device>`, `<appVersionName>`, `<name>`, `<vendor>`, `<value>`)
 * is its UTF-8 bytes in base64url without padding, `-` for none, clipped at
 * [MAX_NAME_BYTES] for a sensor's name and [MAX_TEXT_BYTES] for the rest, so
 * every line stays well under [WearLinkProtocol.MAX_LINE_LENGTH]. At most
 * [MAX_SENSORS] sensors, [MAX_REGISTRATIONS] registrations and [MAX_FACTS]
 * facts are sent; `<more>` is 1 when the watch had more. A line of a kind a
 * reader does not know is skipped, and so are fields after those it knows.
 *
 * The lines are also how a watch is kept as a test fixture: a report a
 * wearer sends reads back with [parse].
 */
object WearLinkHardware {
    const val GET: String = "GET_HW"
    const val LINE: String = "HW"

    const val MAX_SENSORS: Int = 256
    const val MAX_REGISTRATIONS: Int = 32
    const val MAX_FACTS: Int = 32
    const val MAX_NAME_BYTES: Int = 96
    const val MAX_TEXT_BYTES: Int = 48
    private const val MAX_TOKEN_LENGTH: Int = 64
    private const val NONE: String = "-"

    data class Device(
        val sdk: Int,
        val appVersionCode: Long,
        val profile: String,
        val manufacturer: String,
        val model: String,
        val device: String,
        val appVersionName: String,
    )

    data class Sensor(
        val type: String,
        val wakeUp: Boolean,
        val fifoReserved: Int,
        val fifoMax: Int,
        val minDelayMicros: Int,
        val maxDelayMicros: Int,
        val mode: Int,
        val version: Int,
        val name: String,
        val vendor: String,
    )

    data class Registration(val recorder: String, val type: String, val wakeUp: Boolean, val samplingMicros: Int, val latencyMicros: Int)

    data class Fact(val key: String, val value: String)

    /** A watch's whole answer; [more] when it had more of something than a reply carries. */
    data class Report(
        val device: Device?,
        val sensors: List<Sensor>,
        val registrations: List<Registration> = emptyList(),
        val facts: List<Fact> = emptyList(),
        val more: Boolean = false,
    )

    /** The reply's lines for [report], its `END` line last. What goes over a cap is left out and `<more>` says so. */
    fun lines(report: Report): List<String> {
        val sensors = report.sensors.take(MAX_SENSORS)
        val registrations = report.registrations.take(MAX_REGISTRATIONS)
        val facts = report.facts.take(MAX_FACTS)
        val lines = ArrayList<String>(sensors.size + registrations.size + facts.size + 2)
        report.device?.let { lines += format(it) }
        sensors.mapTo(lines, ::format)
        registrations.mapTo(lines, ::format)
        facts.mapTo(lines, ::format)
        val clipped = report.more || sensors.size < report.sensors.size || registrations.size < report.registrations.size || facts.size < report.facts.size
        lines += WearLinkProtocol.formatEnd(lines.size, clipped)
        return lines
    }

    /**
     * The report in [lines]: a reply's, or a kept fixture's. Lines that are not the report's
     * (blank ones, a comment, a kind this build does not know) are skipped; null without any
     * line of it at all.
     */
    fun parse(lines: Iterable<String>): Report? {
        var device: Device? = null
        val sensors = ArrayList<Sensor>()
        val registrations = ArrayList<Registration>()
        val facts = ArrayList<Fact>()
        var more = false
        var seen = false
        for (line in lines) {
            val f = line.trim().split(' ').filter { it.isNotEmpty() }
            if (f.firstOrNull() == WearLinkProtocol.END) {
                more = more || WearLinkProtocol.parseEnd(line)?.more == true
                continue
            }
            if (f.size < 2 || f[0] != LINE) continue
            when (f[1]) {
                "D" -> parseDevice(f)?.let { device = it; seen = true }
                "S" -> parseSensor(f)?.takeIf { sensors.size < MAX_SENSORS }?.let { sensors += it; seen = true }
                "R" -> parseRegistration(f)?.takeIf { registrations.size < MAX_REGISTRATIONS }?.let { registrations += it; seen = true }
                "F" -> parseFact(f)?.takeIf { facts.size < MAX_FACTS }?.let { facts += it; seen = true }
            }
        }
        return if (seen) Report(device, sensors, registrations, facts, more) else null
    }

    /**
     * [report] for a person to read and to send with a report of a watch: the watch and the app,
     * each sensor on a line in the watch's order, what is registered, and the vendor's facts. In
     * plain technical English, the same on every watch and phone, since it is read by whoever
     * answers the report.
     */
    fun describe(report: Report): List<String> = buildList {
        report.device?.let { d ->
            add("${d.manufacturer} ${d.model} (${d.device}), Android API ${d.sdk}")
            add("OpenWatch ${d.appVersionName} (${d.appVersionCode}), batching ${d.profile}")
        }
        add("Sensors: ${report.sensors.size}${if (report.more) " or more" else ""}")
        for (s in report.sensors) {
            val buffer = if (s.fifoMax == 0) "no buffer" else "buffer ${s.fifoReserved}/${s.fifoMax}"
            add("${s.type}${if (s.wakeUp) " (wake-up)" else ""}: $buffer, ${s.minDelayMicros}-${s.maxDelayMicros} us, mode ${s.mode}, ${s.name}, ${s.vendor}, v${s.version}")
        }
        if (report.registrations.isNotEmpty()) add("Registered: ${report.registrations.size}")
        for (r in report.registrations) {
            add("${r.recorder}: ${r.type}${if (r.wakeUp) " (wake-up)" else ""} every ${r.samplingMicros} us, held up to ${r.latencyMicros} us")
        }
        for (f in report.facts) add("${f.key}: ${f.value}")
    }

    /** True for a line of the report, whatever its kind: the lines a reader collects until `END`. */
    fun isLine(line: String): Boolean = line.trimStart().startsWith("$LINE ")

    private fun format(d: Device) =
        "$LINE D ${d.sdk} ${d.appVersionCode} ${token(d.profile)} ${text(d.manufacturer)} ${text(d.model)} ${text(d.device)} ${text(d.appVersionName)}"

    private fun format(s: Sensor) =
        "$LINE S ${token(s.type)} ${flag(s.wakeUp)} ${s.fifoReserved} ${s.fifoMax} ${s.minDelayMicros} ${s.maxDelayMicros} ${s.mode} ${s.version} " +
            "${text(s.name, MAX_NAME_BYTES)} ${text(s.vendor)}"

    private fun format(r: Registration) = "$LINE R ${token(r.recorder)} ${token(r.type)} ${flag(r.wakeUp)} ${r.samplingMicros} ${r.latencyMicros}"

    private fun format(f: Fact) = "$LINE F ${token(f.key)} ${text(f.value)}"

    private fun parseDevice(f: List<String>): Device? {
        if (f.size < 9) return null
        return Device(
            sdk = f[2].toIntOrNull() ?: return null,
            appVersionCode = f[3].toLongOrNull() ?: return null,
            profile = f[4].takeIf(::isToken) ?: return null,
            manufacturer = untext(f[5]) ?: return null,
            model = untext(f[6]) ?: return null,
            device = untext(f[7]) ?: return null,
            appVersionName = untext(f[8]) ?: return null,
        )
    }

    private fun parseSensor(f: List<String>): Sensor? {
        if (f.size < 12) return null
        return Sensor(
            type = f[2].takeIf(::isToken) ?: return null,
            wakeUp = unflag(f[3]) ?: return null,
            fifoReserved = f[4].toIntOrNull() ?: return null,
            fifoMax = f[5].toIntOrNull() ?: return null,
            minDelayMicros = f[6].toIntOrNull() ?: return null,
            maxDelayMicros = f[7].toIntOrNull() ?: return null,
            mode = f[8].toIntOrNull() ?: return null,
            version = f[9].toIntOrNull() ?: return null,
            name = untext(f[10]) ?: return null,
            vendor = untext(f[11]) ?: return null,
        )
    }

    private fun parseRegistration(f: List<String>): Registration? {
        if (f.size < 7) return null
        return Registration(
            recorder = f[2].takeIf(::isToken) ?: return null,
            type = f[3].takeIf(::isToken) ?: return null,
            wakeUp = unflag(f[4]) ?: return null,
            samplingMicros = f[5].toIntOrNull() ?: return null,
            latencyMicros = f[6].toIntOrNull() ?: return null,
        )
    }

    private fun parseFact(f: List<String>): Fact? {
        if (f.size < 4) return null
        return Fact(key = f[2].takeIf(::isToken) ?: return null, value = untext(f[3]) ?: return null)
    }

    private fun flag(on: Boolean) = if (on) "1" else "0"

    private fun unflag(value: String): Boolean? = when (value) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun isTokenChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '_' || c == '-'

    private fun isToken(value: String) = value.isNotEmpty() && value.length <= MAX_TOKEN_LENGTH && value.all(::isTokenChar)

    /** [value] as a token: any other character as `_`, clipped, `_` for nothing. */
    private fun token(value: String): String =
        value.take(MAX_TOKEN_LENGTH).map { if (isTokenChar(it)) it else '_' }.joinToString("").ifEmpty { "_" }

    /** [value] as text on the wire: clipped at a character's edge to at most [maxBytes] UTF-8 bytes. */
    private fun text(value: String, maxBytes: Int = MAX_TEXT_BYTES): String {
        var end = value.length
        while (end > 0 && value.substring(0, end).toByteArray(Charsets.UTF_8).size > maxBytes) end--
        // Never between the two halves of one character.
        if (end > 0 && end < value.length && Character.isHighSurrogate(value[end - 1])) end--
        if (end == 0) return NONE
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.substring(0, end).toByteArray(Charsets.UTF_8))
    }

    /** The text of a wire field, or null when it is not base64url of UTF-8. */
    private fun untext(field: String): String? {
        if (field == NONE) return ""
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(field))).toString()
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }
    }
}
