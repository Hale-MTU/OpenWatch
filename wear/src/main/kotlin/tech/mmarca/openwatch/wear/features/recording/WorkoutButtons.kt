package tech.mmarca.openwatch.wear.features.recording

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The watch's buttons and the water lock while a workout is on screen. The activity hands every key,
 * touch and crown event here first ([onKey], [swallows]); the running workout's screen says what a
 * press does ([listener]) for as long as it shows.
 *
 * Locked, the screen takes no touch and no crown or bezel turn, so water on the glass changes
 * nothing; only a button reaches the workout, and a long press of one unlocks it.
 */
internal class WorkoutButtons(
    /**
     * Whether the watch has a button this app reads (the back key or a stem key). A watch without one
     * (the crown and the side button are the system's on a Pixel Watch) could never be unlocked, so it
     * is never locked.
     */
    val hasButton: Boolean = deviceHasButton(),
) {

    private val presses = ButtonPresses()

    /** What a press does, set by the running workout's screen; null while it is not shown. */
    var listener: ((ButtonPresses.Press) -> Unit)? = null

    /** Whether the water lock is on. Compose state: the screen draws the lock from it. Never on without a button. */
    var locked by mutableStateOf(false)
        private set

    /** The workout a lock at its start was set for, so a screen opened again does not lock it again. */
    private var lockedAtStartOf: Long? = null

    fun lock(on: Boolean) {
        locked = on && hasButton
    }

    /** Locks the workout that started at [startMillis], once: a wearer who unlocked it keeps it so. */
    fun lockAtStart(startMillis: Long) {
        if (lockedAtStartOf == startMillis) return
        lockedAtStartOf = startMillis
        lock(true)
    }

    /** True when the event was a workout's button press, which then goes no further (not back, for one). */
    fun onKey(event: KeyEvent): Boolean {
        val target = listener ?: return false
        if (!presses.reads(event.keyCode)) return false
        val press = when {
            event.isCanceled -> null.also { presses.cancel() }
            event.action == KeyEvent.ACTION_DOWN -> presses.onDown(event.keyCode, event.eventTime, event.repeatCount)
            event.action == KeyEvent.ACTION_UP -> presses.onUp(event.keyCode, event.eventTime)
            else -> null
        }
        press?.let(target)
        return true
    }

    /** True when the water lock drops [event]: any touch, and a turn of the crown or the bezel. */
    fun swallows(event: MotionEvent): Boolean =
        locked && listener != null &&
            (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) || event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER))
}

private fun deviceHasButton(): Boolean =
    runCatching { KeyCharacterMap.deviceHasKeys(ButtonPresses.BUTTONS.toIntArray()).any { it } }.getOrDefault(false)

/** The activity's [WorkoutButtons]; a preview and a test have one of their own. */
internal val LocalWorkoutButtons = staticCompositionLocalOf { WorkoutButtons() }
