package tech.mmarca.openwatch.devices.wearos

import tech.mmarca.openwatch.wearlink.WearLinkHardware

/**
 * A watch's hardware report as the text the phone shows and the wearer copies or shares: the
 * lines a person reads ([WearLinkHardware.describe]), then the same report as the watch sent
 * it, which whoever answers keeps as a test fixture as it is. It is what the watch said and
 * nothing of the phone's: no name the wearer gave the watch, no address, no time.
 */
object WearOsHardwareReportText {
    /** The line between the two halves; a reader of the second half skips everything before it. */
    const val RAW_HEADER: String = "--- as sent by the watch ---"

    fun of(report: WearLinkHardware.Report): String =
        (WearLinkHardware.describe(report) + "" + RAW_HEADER + WearLinkHardware.lines(report)).joinToString("\n")
}
