package tech.mmarca.openwatch.devices.huawei

import androidx.health.connect.client.records.ExerciseSessionRecord
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.domain.model.ActivityRecordSource

/** A band's workout as the activity write the app's other watches use. */
class HuaweiWorkoutImportTest {

    private fun totals(type: Int?, start: Long = 1_000, end: Long = 2_800, vo2: Double? = 45.0) = HuaweiWorkoutTotals(
        number = 3, startEpochSecond = start, endEpochSecond = end, type = type, kilocalories = 310, distanceMeters = 5021, steps = 5400,
        activeSeconds = 1700, elevationGainMeters = 12.5, elevationLossMeters = 10.0, vo2Max = vo2, minHeartRate = 90, maxHeartRate = 160,
        aerobicEffect = 3.1, anaerobicEffect = 1.2, recoveryMinutes = 600, trainingLoad = 80,
    )

    private val samples = listOf(
        HuaweiWorkoutSample(1_000, heartRate = 120, metersPerSecond = 2.8, stepRate = 160),
        HuaweiWorkoutSample(1_005, heartRate = 125, metersPerSecond = 0.0, stepRate = 162),
        // Outside the workout's span: Health Connect would stack it on the end.
        HuaweiWorkoutSample(3_000, heartRate = 130),
    )

    @Test
    fun `a run is a running session with its totals and series, keyed by the band and its start`() {
        val request = HuaweiWorkoutImport.request(totals(type = 1), samples, salt = "")!!

        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, request.exerciseType)
        assertEquals(5400L, request.stepsCount)
        assertEquals(5021.0, request.distanceMeters!!, 0.0)
        assertEquals(12.5, request.elevationGainedMeters!!, 0.0)
        assertEquals(310.0, request.activeCaloriesKcal!!, 0.0)
        assertEquals(listOf(120L, 125L), request.bleSamples.heartRateSamples.map { it.beatsPerMinute })
        assertEquals(1, request.bleSamples.speedSamples.size)
        assertTrue(request.bleSamples.speedSamples.single().isRunning)
        assertEquals(listOf(160L, 162L), request.bleSamples.stepsCadenceSamples.map { it.stepsPerMinute })
        assertEquals(ActivityRecordSource.WATCH, request.source)
        assertEquals("huawei_1000", request.importKey)
        assertEquals("huaweiab12cd34_1000", HuaweiWorkoutImport.request(totals(type = 1), samples, salt = "ab12cd34")!!.importKey)
    }

    @Test
    fun `a ride counts no steps and has no step cadence, and an unknown kind is other`() {
        val ride = HuaweiWorkoutImport.request(totals(type = 3), samples, salt = "")!!

        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_BIKING, ride.exerciseType)
        assertNull(ride.stepsCount)
        assertTrue(ride.bleSamples.stepsCadenceSamples.isEmpty())
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT, HuaweiWorkoutImport.exerciseType(250))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT, HuaweiWorkoutImport.exerciseType(null))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL, HuaweiWorkoutImport.exerciseType(6))
    }

    @Test
    fun `a workout with no span is none, and its VO2 max is at its end`() {
        assertNull(HuaweiWorkoutImport.request(totals(type = 1, start = 2_000, end = 2_000), samples, salt = ""))
        val device = HuaweiDayImport.device("HUAWEI Band 11-3F7", "CDY-B19")
        val vo2 = HuaweiWorkoutImport.vo2(totals(type = 1), ZoneId.of("UTC"), "", device)!!

        assertEquals(45.0, vo2.vo2MillilitersPerMinuteKilogram, 0.0)
        assertEquals(2_800L, vo2.time.epochSecond)
        assertNull(HuaweiWorkoutImport.vo2(totals(type = 1, vo2 = null), ZoneId.of("UTC"), "", device))
    }

    @Test
    fun `a route whose file holds no altitude takes the nearest sample's, and one that holds its own keeps it`() {
        val heights = listOf(HuaweiWorkoutSample(1_100, altitudeMeters = 650.0), HuaweiWorkoutSample(1_160, altitudeMeters = 655.0))
        val bare = listOf(
            HuaweiRoutePoint(1_105, 40.0, -3.0, null, paused = false),
            HuaweiRoutePoint(1_150, 40.001, -3.0, null, paused = false),
            // Further than a minute from any sample: no altitude.
            HuaweiRoutePoint(1_400, 40.002, -3.0, null, paused = false),
        )

        val points = HuaweiWorkoutImport.routePoints(totals(type = 1), bare, heights)
        assertEquals(listOf(650.0, 655.0, null), points.map { it.altitudeMeters })

        val own = bare.map { HuaweiRoutePoint(it.epochSecond, it.latitude, it.longitude, 700.0, it.paused) }
        assertTrue(HuaweiWorkoutImport.routePoints(totals(type = 1), own, heights).all { it.altitudeMeters == 700.0 })
    }
}
