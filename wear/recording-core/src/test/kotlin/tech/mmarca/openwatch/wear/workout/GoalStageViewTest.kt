package tech.mmarca.openwatch.wear.workout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wear.workout.GoalStageView.Quantity
import tech.mmarca.openwatch.wear.workout.GoalStageView.Side

class GoalStageViewTest {

    private fun snap(
        seconds: Long = 600,
        metres: Int? = 3_200,
        speed: Double? = null,
        bpm: Int? = null,
        paused: Boolean = false,
        kcal: Double? = null,
    ) = WorkoutSnapshot(
        activeSeconds = seconds, paused = paused, distanceMetres = metres, speedMetresPerSecond = speed,
        averageSpeedMetresPerSecond = null, steps = null, cadenceStepsPerMinute = null, ascentMetres = null,
        floors = null, heartRateBpm = bpm, averageHeartRateBpm = null, maxHeartRateBpm = null, waitingForFix = false,
        activeKcal = kcal,
    )

    @Test
    fun `no goal has no page`() {
        assertNull(GoalStageView.of(WorkoutGoal.Open, snap()))
        assertFalse(GoalStageView.hasPage(WorkoutGoal.Open))
        assertTrue(GoalStageView.hasPage(WorkoutGoal.Zone(2)))
    }

    @Test
    fun `a distance goal says how far and how much is left`() {
        val view = GoalStageView.of(WorkoutGoal.Distance(5_000), snap()) as GoalStageView.Amount
        assertEquals(3_200, view.done)
        assertEquals(1_800, view.remaining)
        assertEquals(0.64f, view.fraction, 0.001f)
        assertFalse(view.reached)
    }

    @Test
    fun `a distance goal with no fix has no figure and an empty ring, past the target the remainder stays zero`() {
        val none = GoalStageView.of(WorkoutGoal.Distance(5_000), snap(metres = null)) as GoalStageView.Amount
        assertNull(none.remaining)
        assertEquals(0f, none.fraction, 0f)
        val over = GoalStageView.of(WorkoutGoal.Distance(5_000), snap(metres = 5_400)) as GoalStageView.Amount
        assertEquals(0, over.remaining)
        assertEquals(1f, over.fraction, 0f)
        assertTrue(over.reached)
    }

    @Test
    fun `time and calorie goals count active seconds and energy`() {
        val time = GoalStageView.of(WorkoutGoal.Time(1_800), snap(seconds = 450)) as GoalStageView.Amount
        assertEquals(GoalStageView.Measure.TIME, time.measure)
        assertEquals(1_350, time.remaining)
        val kcal = GoalStageView.of(WorkoutGoal.Calories(300), snap(kcal = 120.9)) as GoalStageView.Amount
        assertEquals(180, kcal.remaining)
        assertNull((GoalStageView.of(WorkoutGoal.Calories(300), snap()) as GoalStageView.Amount).done)
    }

    @Test
    fun `a pace goal compares the speed with the target pace, with a tolerance band`() {
        // 5 km in 25 min is 300 s/km.
        val goal = WorkoutGoal.Pace(5_000, 1_500)
        fun dev(speed: Double?, paused: Boolean = false) =
            (GoalStageView.of(goal, snap(speed = speed, paused = paused)) as GoalStageView.PaceTarget).deviation
        // 4:48 /km = 288 s/km: 12 s/km faster than 300, 7 outside the 5 s tolerance.
        val fast = dev(1000.0 / 288)!!
        assertEquals(Side.ABOVE, fast.side)
        assertEquals(7, fast.amount)
        assertEquals(Quantity.PACE, fast.quantity)
        assertTrue(fast.position > 0f)
        val slow = dev(1000.0 / 330)!!
        assertEquals(Side.BELOW, slow.side)
        assertEquals(25, slow.amount)
        assertTrue(slow.position < 0f)
        assertEquals(Side.WITHIN, dev(1000.0 / 303)!!.side)
        assertNull(dev(null))
        assertNull("standing still has no pace", dev(0.1))
        assertNull("nothing while paused", dev(3.0, paused = true))
        assertEquals(300, (GoalStageView.of(goal, snap()) as GoalStageView.PaceTarget).targetSecondsPerKm)
    }

    @Test
    fun `the bar position saturates`() {
        val far = GoalStageView.paceDeviation(1000.0 / 100, fast = 240, slow = 299)!!
        assertEquals(1f, far.position, 0f)
        val low = GoalStageView.heartDeviation(40, 120, 140)!!
        assertEquals(-1f, low.position, 0f)
        assertEquals(80, low.amount)
    }

    @Test
    fun `a zone goal is the distance of the rate to the zone`() {
        val view = GoalStageView.of(WorkoutGoal.Zone(4), snap(bpm = 150), zoneBpm = 158..171) as GoalStageView.ZoneTarget
        assertEquals(Side.BELOW, view.deviation!!.side)
        assertEquals(8, view.deviation!!.amount)
        assertEquals(Quantity.HEART_RATE, view.deviation!!.quantity)
        val noBasis = GoalStageView.of(WorkoutGoal.Zone(4), snap(bpm = 150)) as GoalStageView.ZoneTarget
        assertNull(noBasis.deviation)
        assertNull(noBasis.lowBpm)
        val inside = GoalStageView.of(WorkoutGoal.Zone(4), snap(bpm = 160), 158..171) as GoalStageView.ZoneTarget
        assertEquals(Side.WITHIN, inside.deviation!!.side)
    }

    @Test
    fun `an interval workout names the round, its remainder and what follows`() {
        val goal = WorkoutGoal.Interval(workSeconds = 60, restSeconds = 30, rounds = 2)
        val work = GoalStageView.of(goal, snap(seconds = 20)) as GoalStageView.IntervalRound
        assertTrue(work.work)
        assertEquals(40, work.remainingSeconds)
        assertEquals(30, work.nextSeconds)
        assertFalse(work.nextWork)
        val rest = GoalStageView.of(goal, snap(seconds = 70)) as GoalStageView.IntervalRound
        assertFalse(rest.work)
        assertEquals(60, rest.nextSeconds)
        val last = GoalStageView.of(goal, snap(seconds = 100)) as GoalStageView.IntervalRound
        assertEquals(2, last.round)
        assertNull(last.nextSeconds)
        assertEquals(GoalStageView.IntervalsDone(2), GoalStageView.of(goal, snap(seconds = 500)))
    }
}

class NudgeLimiterTest {
}
