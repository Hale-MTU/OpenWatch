package tech.mmarca.openwatch.wear.features.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wear.workout.WorkoutGoal
import tech.mmarca.openwatch.wearlink.WorkoutSport

class GoalKindTest {
    @Test
    fun everyKindRoundTripsItsDefault() {
        for (kind in GoalKind.entries) {
            val values = kind.valuesOf(kind.default)!!
            assertEquals(kind.fields.size, values.size)
            assertEquals(kind.default, kind.goalOf(values))
            assertEquals(kind, GoalKind.of(kind.default))
            assertTrue(values.indices.all { values[it] in kind.fields[it].min..kind.fields[it].max })
        }
    }

    @Test
    fun openHasNoKind() {
        assertNull(GoalKind.of(WorkoutGoal.Open))
    }

    @Test
    fun distanceKindsNeedAGpsSport() {
        val indoor = WorkoutSport.entries.first { !it.gps }
        val outdoor = WorkoutSport.entries.first { it.gps }
        val measures = GoalMeasures(route = true, weight = true, zones = true)
        assertTrue(GoalKind.DISTANCE !in GoalKind.offeredFor(indoor, measures))
        assertTrue(GoalKind.PACE !in GoalKind.offeredFor(indoor, measures))
        assertTrue(GoalKind.DISTANCE in GoalKind.offeredFor(outdoor, measures))
    }

    @Test
    fun aKindIsOfferedOnlyWhereTheWatchMeasuresIt() {
        val outdoor = WorkoutSport.entries.first { it.gps }
        val none = GoalMeasures(route = false, weight = false, zones = false)
        val offered = GoalKind.offeredFor(outdoor, none)
        assertTrue(GoalKind.DISTANCE !in offered && GoalKind.PACE !in offered)
        assertTrue(GoalKind.CALORIES !in offered && GoalKind.ZONE !in offered)
        assertTrue(GoalKind.TIME in offered && GoalKind.INTERVAL in offered)
    }

    @Test
    fun aStepStaysInTheFieldsRangeAndTheGoalReadsBack() {
        for (kind in GoalKind.entries) for (index in kind.fields.indices) {
            val field = kind.fields[index]
            val lowest = kind.stepped(kind.default, index, steps = -10_000)
            val highest = kind.stepped(kind.default, index, steps = 10_000)
            assertEquals(field.min, kind.valuesOf(lowest)!![index])
            assertEquals(field.max, kind.valuesOf(highest)!![index])
            // The service reads the goal from its id, and takes one out of its bounds as no goal.
            for (goal in listOf(lowest, highest)) assertEquals(goal, WorkoutGoal.fromId(goal.id))
        }
        assertEquals(WorkoutGoal.Distance(5_500), GoalKind.DISTANCE.stepped(WorkoutGoal.Distance(5_000), 0, 1))
    }
}
