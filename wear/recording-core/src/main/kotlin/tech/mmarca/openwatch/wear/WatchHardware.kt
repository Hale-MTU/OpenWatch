package tech.mmarca.openwatch.wear

/**
 * One sensor as the watch lists it: the facts a decision about it may rest
 * on. [index] is its place in the watch's list, which is itself a fact: of
 * several sensors of one type, the platform's default is the first.
 * [fifoMax] is how many events its buffer holds while the processor sleeps,
 * 0 for a sensor that cannot batch; [mode] is the platform's reporting mode
 * (0 continuous, 1 on change, 2 one shot, 3 special).
 */
data class SensorFacts(
    val index: Int,
    val type: String,
    val wakeUp: Boolean,
    val fifoMax: Int = 0,
    val fifoReserved: Int = 0,
    val mode: Int = 0,
    val minDelayMicros: Int = 0,
    val maxDelayMicros: Int = 0,
    val name: String = "",
    val vendor: String = "",
    val version: Int = 0,
)

/** A type's default sensor of each kind: the one that wakes the processor to deliver, and the one that does not. */
data class SensorVariants(val wakeUp: SensorFacts?, val nonWakeUp: SensorFacts?) {
    val isPresent: Boolean
        get() = wakeUp != null || nonWakeUp != null
}

/**
 * What this watch has to measure with, as it says itself: its sensor list,
 * read once, in its order. How a standard sensor behaves on one watch (no
 * buffer, no waking variant) is decided from these facts, never from who
 * built the watch. Plain values, so a decision is tested against the lists
 * of the watches seen.
 */
data class WatchHardware(val sensors: List<SensorFacts>, val gps: Boolean = false) {

    /** The defaults of [type], a sensor's string type: the first of each kind in the watch's order, as the platform picks. */
    fun of(type: String): SensorVariants = SensorVariants(
        wakeUp = sensors.firstOrNull { it.type == type && it.wakeUp },
        nonWakeUp = sensors.firstOrNull { it.type == type && !it.wakeUp },
    )

    val heartRate: SensorVariants get() = of(HEART_RATE)
    val heartBeat: SensorVariants get() = of(HEART_BEAT)
    val stepCounter: SensorVariants get() = of(STEP_COUNTER)
    val accelerometer: SensorVariants get() = of(ACCELEROMETER)
    val barometer: SensorVariants get() = of(PRESSURE)
    val offBody: SensorVariants get() = of(OFF_BODY)
    val linearAcceleration: SensorVariants get() = of(LINEAR_ACCELERATION)
    val gravity: SensorVariants get() = of(GRAVITY)

    companion object {
        /** The platform's string types of the sensors the recorders read. */
        const val HEART_RATE = "android.sensor.heart_rate"
        const val HEART_BEAT = "android.sensor.heart_beat"
        const val STEP_COUNTER = "android.sensor.step_counter"
        const val ACCELEROMETER = "android.sensor.accelerometer"
        const val PRESSURE = "android.sensor.pressure"
        const val OFF_BODY = "android.sensor.low_latency_offbody_detect"
        const val LINEAR_ACCELERATION = "android.sensor.linear_acceleration"
        const val GRAVITY = "android.sensor.gravity"

        val NONE = WatchHardware(emptyList())
    }
}
