package tech.mmarca.openwatch.devices.fitbit

import java.time.Duration
import java.time.Instant

/**
 * Whether a workout is likely on, so that a tracker is worth asking more often. The tracker says so
 * only of one that uses the phone's GPS; of any other the heart rate has to tell: over [HIGH] at
 * [IN_A_ROW] readings in a row begins it, and [RESTED] without one ends it. A guess: nothing is
 * recorded as a workout by it.
 */
internal class FitbitEffort {

    /** Whether the tracker asks for the phone's position, which it does for a workout alone. */
    @Volatile
    var usesGps = false

    private var highs = 0
    private var lastHigh = Instant.MIN
    private var raised = false

    fun heard(at: Instant, beatsPerMinute: Int) {
        if (beatsPerMinute <= HIGH) {
            highs = 0
            return
        }
        lastHigh = at
        if (++highs >= IN_A_ROW) raised = true
    }

    fun isOn(at: Instant): Boolean {
        if (raised && Duration.between(lastHigh, at) >= RESTED) {
            raised = false
            highs = 0
        }
        return usesGps || raised
    }

    private companion object {
        const val HIGH = 110
        const val IN_A_ROW = 3
        val RESTED: Duration = Duration.ofMinutes(5)
    }
}
