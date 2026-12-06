package tech.mmarca.openwatch.wear

import java.time.LocalDate
import tech.mmarca.openwatch.wearlink.DaySummary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Last night's skin temperature as a variation: the difference from the
 * wearer's own baseline. The phone works it out when it writes the night to Health
 * Connect, with its own baseline (`WearOsSkinTemperatureImport`), and hands it over
 * with the day's other figures (`PUT_DAY`, [PhoneDays]); the watch only shows it, so
 * the watch and Health Connect agree. Pure, so it is tested off the watch.
 */
internal object SkinVariation {

    /** The nights the tile's chart shows, last night last. */
    const val WEEK_NIGHTS = 7

    sealed interface Status {
        /** No night ended this morning, or the phone has not sent it yet. */
        data object NoNight : Status

        /** Last night is there, but [nightsNeeded] more nights are needed for a baseline. */
        data class Building(val nightsNeeded: Int) : Status

        /** Last night against the baseline, and the last [WEEK_NIGHTS] nights' variations (null where none), oldest first. */
        data class Delta(val celsius: Double, val week: List<Pair<LocalDate, Double?>>) : Status
    }

    /** This morning's status from the phone's [days], by day number. */
    fun status(days: Map<Long, DaySummary>, today: LocalDate): Status {
        val morning = days[today.toEpochDay()]
        val delta = morning?.skinDelta100
        if (delta == null) return morning?.skinNightsNeeded?.let(Status::Building) ?: Status.NoNight
        val week = (WEEK_NIGHTS - 1 downTo 0).map { back ->
            val date = today.minusDays(back.toLong())
            date to days[date.toEpochDay()]?.skinDelta100?.let { it / 100.0 }
        }
        return Status.Delta(delta / 100.0, week)
    }

    /** "+0.3°", "−0.1°", "0.0°": one decimal, signed, a Fahrenheit difference without the 32. */
    fun formatDelta(celsius: Double, unitSystem: UnitSystem): String {
        val value = if (unitSystem == UnitSystem.IMPERIAL) celsius * FAHRENHEIT_PER_CELSIUS else celsius
        val tenths = (value * 10).roundToInt()
        val sign = when {
            tenths > 0 -> "+"
            tenths < 0 -> "−"
            else -> ""
        }
        return sign + String.format(Locale.getDefault(), "%.1f", abs(tenths) / 10.0) + "°"
    }

    private const val FAHRENHEIT_PER_CELSIUS = 1.8
}
