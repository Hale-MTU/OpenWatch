package tech.mmarca.openwatch.wear.features.recording

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wear.workout.WorkoutGoal

/** The goals last set, kept per kind. */
@RunWith(AndroidJUnit4::class)
class GoalTemplatesTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = context.getSharedPreferences("goal_templates", Context.MODE_PRIVATE)

    @Test
    fun eachKindKeepsItsOwnLastGoal() {
        GoalTemplates.write(context, WorkoutGoal.Distance(21_000))
        GoalTemplates.write(context, WorkoutGoal.Time(45 * 60L))
        GoalTemplates.write(context, WorkoutGoal.Open)

        assertEquals(
            mapOf(GoalKind.TIME to WorkoutGoal.Time(45 * 60L), GoalKind.DISTANCE to WorkoutGoal.Distance(21_000)),
            GoalTemplates.read(context, GoalKind.entries),
        )
    }

    @Test
    fun theIntervalAnEarlierVersionKeptIsStillOffered() {
        file.edit().putString("interval", "interval:240:180:4").commit()

        assertEquals(mapOf(GoalKind.INTERVAL to WorkoutGoal.Interval(240, 180, 4)), GoalTemplates.read(context, GoalKind.entries))
    }
}
