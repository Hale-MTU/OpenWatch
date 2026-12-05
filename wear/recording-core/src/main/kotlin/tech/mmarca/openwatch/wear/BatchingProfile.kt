package tech.mmarca.openwatch.wear

/**
 * How the batched recorders register on this watch: the one report latency
 * they share, so their batches arrive in one wake-up, and the variant of its
 * sensor each takes. Decided once from the watch's own sensor list
 * ([decide]); the recorders hold no latency and choose no variant themselves.
 *
 * There is one profile so far, [HUB_40S], tuned on the Galaxy Watch7 and
 * Watch8 sensor hub: the heart rate is the sensor that wakes the processor,
 * and its 40 seconds must fit inside the accelerometer's buffer, which
 * cannot wake the watch and holds 300 readings, 48 seconds at the 6.25 Hz
 * that hub delivers; at a minute the first night kept 30 readings a minute.
 * A second profile needs a watch to tune it on. Where the heart rate cannot
 * wake the watch, [motion] takes the sensors whose buffers outlast the
 * silence between flushes instead (issue #115's watch).
 */
data class BatchingProfile(
    /** The profile's name in the device report. */
    val name: String,
    /** How long the sensor hub may hold readings before it hands them over, microseconds. */
    val reportLatencyMicros: Int,
    /** The heart rate: the waking variant where the watch has one, so its batch wakes the watch; else the other. */
    val heartRate: SensorFacts?,
    /**
     * The sensors that serve the movement minute: the plain accelerometer, or
     * the linear-acceleration and gravity pair whose buffers hold far more,
     * which the recorder sums back to the plain signal. One entry or two;
     * empty on a watch with no movement sensor.
     */
    val motion: List<SensorFacts>,
    val barometer: SensorFacts?,
    /** The step counter that counts while the processor sleeps and reports with the heart rate's batches. */
    val stepCounter: SensorFacts?,
    /** The step counter that wakes the watch itself, taken while the heart rate's batches do not; null without one. */
    val stepCounterWaking: SensorFacts?,
) {
    companion object {
        const val HUB_40S = "hub-40s"

        /** [HUB_40S]'s latency. `MinuteAggregator`'s close lag and `SensorTime`'s stale age count on a batch no later than this. */
        const val HUB_40S_LATENCY_MICROS = 40 * 1_000_000

        /** Five readings a second: enough to count a turn in bed, a fraction of the hub's budget. The sleep minutes' specification rests on it. */
        const val ACCELEROMETER_SAMPLING_MICROS = 200_000

        fun decide(hardware: WatchHardware): BatchingProfile = BatchingProfile(
            name = HUB_40S,
            reportLatencyMicros = HUB_40S_LATENCY_MICROS,
            heartRate = hardware.heartRate.let { it.wakeUp ?: it.nonWakeUp },
            motion = motionOf(hardware),
            barometer = hardware.barometer.nonWakeUp,
            stepCounter = hardware.stepCounter.nonWakeUp,
            stepCounterWaking = hardware.stepCounter.wakeUp,
        )

        /**
         * The movement minute's sensors, from the facts alone. The plain
         * accelerometer where the heart rate's batch wakes the watch: its
         * buffer has only to last the report latency, which each wake-up's
         * flush empties. Where nothing wakes the watch — a heart rate
         * without its waking variant — the only flushes are the sleep hold's
         * timer and chance wake-ups, and a buffer of a minute loses the
         * minutes between them (issue #115's watch: 950 readings at 12.5 Hz,
         * 76 seconds, against flushes minutes apart). There the
         * linear-acceleration and gravity pair stands in where both can
         * batch and each holds more than the plain one: the two sum back to
         * the plain signal, whose features the sleep minutes read, and their
         * buffers hold hours.
         */
        private fun motionOf(hardware: WatchHardware): List<SensorFacts> {
            val plain = hardware.accelerometer.nonWakeUp ?: return emptyList()
            if (hardware.heartRate.wakeUp != null) return listOf(plain)
            val linear = hardware.linearAcceleration.nonWakeUp
            val gravity = hardware.gravity.nonWakeUp
            if (linear == null || gravity == null) return listOf(plain)
            if (linear.mode != 0 || gravity.mode != 0) return listOf(plain)
            if (bufferSeconds(linear) <= bufferSeconds(plain) || bufferSeconds(gravity) <= bufferSeconds(plain)) {
                return listOf(plain)
            }
            return listOf(linear, gravity)
        }

        /**
         * How long [sensor]'s buffer holds readings at the movement sampling
         * period, in seconds: at the requested period unless the sensor
         * cannot go that slow ([SensorFacts.maxDelayMicros] is the slowest
         * period it honors, 0 for no limit), in which case at its slowest.
         */
        private fun bufferSeconds(sensor: SensorFacts): Double {
            val periodMicros = when (sensor.maxDelayMicros) {
                0 -> ACCELEROMETER_SAMPLING_MICROS.toLong()
                else -> minOf(ACCELEROMETER_SAMPLING_MICROS.toLong(), sensor.maxDelayMicros.toLong())
            }
            return sensor.fifoMax * periodMicros / 1_000_000.0
        }
    }
}
