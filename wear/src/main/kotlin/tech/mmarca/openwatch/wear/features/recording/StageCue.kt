package tech.mmarca.openwatch.wear.features.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import tech.mmarca.openwatch.wear.workout.GoalStageView

/** How long the goal page shows by itself when a stage changes, before the page the wearer was on comes back. */
internal const val STAGE_PEEK_MILLIS = 3_500L

/** A number that changes whenever the intervals' round or part does; null for a view that has no stages. */
internal fun stageKeyOf(view: GoalStageView?): Int? = when (view) {
    is GoalStageView.IntervalRound -> view.round * 2 + if (view.work) 0 else 1
    is GoalStageView.IntervalsDone -> Int.MAX_VALUE
    else -> null
}

/**
 * Shows an interval's change of part: the recorder's buzz is felt at once, and the goal page is shown for
 * [STAGE_PEEK_MILLIS], then the page the wearer was on if they have not moved on. Only a change is shown, not the
 * first state seen.
 */
@Composable
internal fun StageCueEffect(screenState: RecordingScreenState, state: RecordingUiState) {
    val goalIndex = screenState.pages.indexOf(WorkoutPage.GOAL)
    val key = stageKeyOf(state.goalStage)
    LaunchedEffect(key, goalIndex) {
        val previous = screenState.seenStage
        screenState.seenStage = key
        if (previous == null || key == null || previous == key || goalIndex < 0) return@LaunchedEffect
        val pager = screenState.pagerState
        val back = pager.currentPage
        if (back == goalIndex) return@LaunchedEffect
        pager.animateScrollToPage(goalIndex)
        delay(STAGE_PEEK_MILLIS)
        if (pager.currentPage == goalIndex) pager.scrollToPage(back.coerceAtMost(pager.pageCount - 1))
    }
}
