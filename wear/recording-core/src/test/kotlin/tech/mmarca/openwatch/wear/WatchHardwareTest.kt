package tech.mmarca.openwatch.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch's sensor list as facts, and the batching decided from it. */
class WatchHardwareTest {

    private fun list(vararg sensors: Pair<String, Boolean>) =
        WatchHardware(sensors.mapIndexed { index, (type, wakeUp) -> SensorFacts(index, type, wakeUp, name = "s$index") })

    /** What a Galaxy Watch lists of the sensors the recorders read: both heart rate variants, the rest non-waking, the off-body waking. */
    private val galaxy = list(
        WatchHardware.ACCELEROMETER to false,
        WatchHardware.HEART_RATE to false,
        WatchHardware.HEART_RATE to true,
        WatchHardware.STEP_COUNTER to false,
        WatchHardware.PRESSURE to false,
        WatchHardware.OFF_BODY to true,
    )

    @Test
    fun `a type's defaults are the first of each kind in the watch's order`() {
        val hardware = list(
            WatchHardware.HEART_RATE to false,
            WatchHardware.HEART_RATE to true,
            WatchHardware.HEART_RATE to true,
            WatchHardware.HEART_RATE to false,
        )

        assertEquals("s1", hardware.heartRate.wakeUp?.name)
        assertEquals("s0", hardware.heartRate.nonWakeUp?.name)
        assertEquals(1, hardware.heartRate.wakeUp?.index)
    }

    @Test
    fun `a sensor the watch lacks has neither variant, and one variant alone is told apart`() {
        val hardware = list(WatchHardware.STEP_COUNTER to true)

        assertFalse(hardware.barometer.isPresent)
        assertNull(hardware.barometer.wakeUp)
        assertTrue(hardware.stepCounter.isPresent)
        assertNull(hardware.stepCounter.nonWakeUp)
        assertFalse(WatchHardware.NONE.heartRate.isPresent)
    }

    @Test
    fun `on a Galaxy Watch every batched recorder shares 40 seconds, and the heart rate takes the waking variant`() {
        val profile = BatchingProfile.decide(galaxy)

        assertEquals(BatchingProfile.HUB_40S, profile.name)
        assertEquals(40_000_000, profile.reportLatencyMicros)
        assertEquals(true, profile.heartRate?.wakeUp)
        assertEquals(listOf(WatchHardware.ACCELEROMETER), profile.motion.map { it.type })
        assertEquals(false, profile.motion.single().wakeUp)
        assertEquals(false, profile.barometer?.wakeUp)
        assertEquals(false, profile.stepCounter?.wakeUp)
        // No waking step counter there: the non-waking one stays while the heart rate rests.
        assertNull(profile.stepCounterWaking)
    }

    @Test
    fun `a watch whose heart rate cannot wake it still records from the variant it has`() {
        val profile = BatchingProfile.decide(list(WatchHardware.HEART_RATE to false, WatchHardware.STEP_COUNTER to false, WatchHardware.STEP_COUNTER to true))

        assertEquals(false, profile.heartRate?.wakeUp)
        assertEquals(false, profile.stepCounter?.wakeUp)
        assertEquals(true, profile.stepCounterWaking?.wakeUp)
    }

    @Test
    fun `a recorder whose sensor the watch lacks has none to register, and a waking-only one is not the recorder's default`() {
        val profile = BatchingProfile.decide(list(WatchHardware.STEP_COUNTER to true, WatchHardware.ACCELEROMETER to true))

        assertNull(profile.heartRate)
        assertNull(profile.barometer)
        // As the platform's default sensor of these types is the non-waking one.
        assertNull(profile.stepCounter)
        assertEquals(emptyList<SensorFacts>(), profile.motion)
        assertEquals(true, profile.stepCounterWaking?.wakeUp)
    }

    @Test
    fun `no watch is given a longer latency than the one the recorders' other timings were chosen for`() {
        // The minute aggregator's close lag, the stale-event age and the flush delays count on a batch within 40 seconds.
        for (hardware in listOf(galaxy, WatchHardware.NONE, list(WatchHardware.HEART_RATE to false))) {
            assertTrue(BatchingProfile.decide(hardware).reportLatencyMicros <= BatchingProfile.HUB_40S_LATENCY_MICROS)
        }
    }
}
