package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.devices.core.LiveReading
import tech.mmarca.openwatch.devices.core.LiveReadingKind
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * A tracker's heart rate and the day's steps, asked for each second while someone collects them
 * (the device screen, an app over OpenLink), one stream per tracker however many do. The link is up
 * for as long and a few seconds after, and dialled again if it drops. A tracker that refuses its
 * key is not: only another key helps. One still to be set up is asked again now and then. Nothing here is written to Health Connect: that is the [FitbitRecorder]'s.
 */
@Singleton
class FitbitLiveStream(
    private val sessions: FitbitSessions,
    private val store: FitbitStore,
    private val scope: CoroutineScope,
    private val now: () -> Instant,
) {
    @Inject
    constructor(sessions: FitbitSessions, store: FitbitStore, @ApplicationScope scope: CoroutineScope) :
        this(sessions, store, scope, Instant::now)

    private val streams = mutableMapOf<String, Flow<LiveReading>>()

    fun readings(device: BleSensorDevice): Flow<LiveReading> = synchronized(streams) {
        streams.getOrPut(device.id) {
            flow { stream(device) }
                .retryWhen { cause, _ ->
                    if (cause is CancellationException) return@retryWhen false
                    delay(if (cause is FitbitRefusalException) ASK_AGAIN else REDIAL)
                    true
                }
                .shareIn(scope, SharingStarted.WhileSubscribed(STOP_GRACE.inWholeMilliseconds), replay = 0)
        }
    }

    /** Lets go of a removed tracker's stream; its link ends with its last collector. */
    fun forget(deviceId: String) {
        synchronized(streams) { streams.remove(deviceId) }
    }

    private suspend fun FlowCollector<LiveReading>.stream(device: BleSensorDevice) {
        if (store.isRefused(device.id)) awaitCancellation()
        sessions.use(device, RadioLeaseOwner.LIVE) { session ->
            sessions.readInfo(device.id, session)
            while (true) {
                val activity = sessions.measured(device.id, session)
                val at = now().toEpochMilli()
                activity.heartRateBpm?.let { emit(LiveReading(LiveReadingKind.HEART_RATE, at, it.toDouble())) }
                activity.stepsToday?.let { emit(LiveReading(LiveReadingKind.STEPS, at, it.toDouble())) }
                delay(EVERY)
            }
        }
    }

    private companion object {
        val EVERY = 1.seconds
        val REDIAL = 10.seconds
        val ASK_AGAIN = 5.minutes

        /** Keeps the link through a rotation. */
        val STOP_GRACE = 5.seconds
    }
}
