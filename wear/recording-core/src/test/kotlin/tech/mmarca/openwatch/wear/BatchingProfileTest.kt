package tech.mmarca.openwatch.wear

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The movement minute's sensors, decided from the facts alone: the plain
 * accelerometer where the heart rate's batch wakes the watch, the
 * linear-acceleration and gravity pair where nothing does and the plain
 * one's buffer cannot outlast the silence between flushes (issue #115's
 * watch, whose pair holds hours against 76 seconds).
 */
class BatchingProfileTest {

    /** A Galaxy Watch7's hub, as far as the profile reads it: a waking heart rate, a 300-reading accelerometer. */
    private val galaxy = WatchHardware(
        listOf(
            SensorFacts(0, WatchHardware.ACCELEROMETER, wakeUp = false, fifoMax = 300, maxDelayMicros = 160_000, name = "accelerometer"),
            SensorFacts(1, WatchHardware.HEART_RATE, wakeUp = false, fifoMax = 600, name = "heart rate"),
            SensorFacts(2, WatchHardware.HEART_RATE, wakeUp = true, fifoMax = 600, name = "heart rate, batched"),
            SensorFacts(3, WatchHardware.LINEAR_ACCELERATION, wakeUp = false, fifoMax = 0, name = "linear acceleration"),
            SensorFacts(4, WatchHardware.GRAVITY, wakeUp = false, fifoMax = 0, name = "gravity"),
        ),
    )

    /** A OnePlus Watch 2R's, as its report reads: nothing wakes, the accelerometer holds 950 readings, the pair hours. */
    private val oneplus = WatchHardware(
        listOf(
            SensorFacts(0, WatchHardware.ACCELEROMETER, wakeUp = false, fifoMax = 950, maxDelayMicros = 80_000, name = "accelerometer"),
            SensorFacts(1, WatchHardware.HEART_RATE, wakeUp = false, fifoMax = 40_960, mode = 1, name = "heart rate"),
            SensorFacts(2, WatchHardware.LINEAR_ACCELERATION, wakeUp = false, fifoMax = 40_960, name = "linear acceleration"),
            SensorFacts(3, WatchHardware.GRAVITY, wakeUp = false, fifoMax = 40_960, name = "gravity"),
        ),
    )

    @Test
    fun `where the heart rate wakes the watch, the plain accelerometer serves the movement minute`() {
        val profile = BatchingProfile.decide(galaxy)
        assertEquals(listOf("accelerometer"), profile.motion.map { it.name })
    }

    @Test
    fun `where nothing wakes the watch and the pair's buffers hold more, the pair serves the movement minute`() {
        val profile = BatchingProfile.decide(oneplus)
        assertEquals(listOf("linear acceleration", "gravity"), profile.motion.map { it.name })
    }

    @Test
    fun `where nothing wakes the watch and the pair cannot batch, the plain accelerometer stands`() {
        val withoutPair = oneplus.copy(
            sensors = oneplus.sensors.filter { it.type !in listOf(WatchHardware.LINEAR_ACCELERATION, WatchHardware.GRAVITY) },
        )
        assertEquals(listOf("accelerometer"), BatchingProfile.decide(withoutPair).motion.map { it.name })

        // The pair of a hub that computes them but cannot batch them, as a Galaxy's cannot.
        val unbatched = oneplus.copy(
            sensors = oneplus.sensors.map {
                if (it.type == WatchHardware.LINEAR_ACCELERATION || it.type == WatchHardware.GRAVITY) it.copy(fifoMax = 0) else it
            },
        )
        assertEquals(listOf("accelerometer"), BatchingProfile.decide(unbatched).motion.map { it.name })
    }

    @Test
    fun `where nothing wakes the watch and the pair's buffers last no longer, the plain accelerometer stands`() {
        // 380 readings at 5 Hz last as long as the plain one's 950 at its 12.5 Hz: 76 seconds.
        val equal = oneplus.copy(
            sensors = oneplus.sensors.map {
                if (it.type == WatchHardware.LINEAR_ACCELERATION || it.type == WatchHardware.GRAVITY) it.copy(fifoMax = 380) else it
            },
        )
        assertEquals(listOf("accelerometer"), BatchingProfile.decide(equal).motion.map { it.name })
    }

    @Test
    fun `a watch with no accelerometer has no movement sensor`() {
        assertEquals(emptyList<SensorFacts>(), BatchingProfile.decide(WatchHardware.NONE).motion)
    }
}
