package tech.mmarca.openwatch.devices.fitbit

import android.app.AlarmManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** How a tracker's recording goes on while the phone sleeps, when a coroutine's delay stands still. A port, so it is tested without a phone. */
interface FitbitWakes {

    /** Runs [body] with the phone kept awake, a minute at most. */
    suspend fun <T> awake(body: suspend () -> T): T

    /** Runs [body] like [awake], once about [pause] has passed. */
    suspend fun <T> after(pause: Duration, body: suspend () -> T): T
}

/**
 * [FitbitWakes] by Android's alarms, the kind that asks for no permission and may come late by
 * three quarters of the wait. A paired tracker's association lifts the limit Android's idle
 * mode puts on them. An app with none waits for its next chance: whichever comes first of the
 * alarm and a plain delay ends the wait.
 */
@Singleton
class AlarmFitbitWakes @Inject constructor(@param:ApplicationContext private val context: Context) : FitbitWakes {

    override suspend fun <T> awake(body: suspend () -> T): T = holding { lock ->
        lock?.acquire(LONGEST.inWholeMilliseconds)
        body()
    }

    override suspend fun <T> after(pause: Duration, body: suspend () -> T): T = holding { lock ->
        withTimeoutOrNull(pause * 2) { alarm(pause) { lock?.acquire(LONGEST.inWholeMilliseconds) } }
            ?: lock?.acquire(LONGEST.inWholeMilliseconds)
        body()
    }

    private suspend fun <T> holding(body: suspend (PowerManager.WakeLock?) -> T): T {
        val lock = context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
            ?.apply { setReferenceCounted(false) }
        try {
            return body(lock)
        } finally {
            if (lock?.isHeld == true) lock.release()
        }
    }

    /** Returns when the alarm goes off, [onTime] run first: Android itself keeps the phone awake no longer than that. */
    private suspend fun alarm(pause: Duration, onTime: () -> Unit) = suspendCancellableCoroutine { waiting ->
        val alarms = context.getSystemService(AlarmManager::class.java)
        val listener = AlarmManager.OnAlarmListener {
            if (waiting.isActive) {
                onTime()
                waiting.resume(Unit)
            }
        }
        waiting.invokeOnCancellation { alarms.cancel(listener) }
        alarms.set(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + pause.inWholeMilliseconds,
            TAG,
            listener,
            Handler(Looper.getMainLooper()),
        )
    }

    private companion object {
        const val TAG = "OpenWatch:fitbit"
        val LONGEST = 1.minutes
    }
}
