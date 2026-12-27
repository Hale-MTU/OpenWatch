package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * Finds a tracker from the phone. No alert of its own is known that a phone could set off, but it
 * buzzes for a notification: so it is sent one, with one button, again every few seconds ([EVERY]),
 * until the phone stops it, the wearer presses the button, or [LASTS] have passed; then the last one
 * is taken down. It needs no switch of the notifications'.
 */
@Singleton
class FitbitFinder internal constructor(
    private val sessions: FitbitSessions,
    private val wakes: FitbitWakes,
    private val texts: FitbitNotificationTexts,
    private val records: FitbitRecordIds,
    private val now: () -> Instant,
) {

    @Inject
    constructor(sessions: FitbitSessions, wakes: FitbitWakes, texts: FitbitNotificationTexts, records: FitbitRecordIds) :
        this(sessions, wakes, texts, records, Instant::now)

    /**
     * Has the tracker buzz until [stop] completes, and returns whether it could be told: false where
     * it could not be reached, or would have none of it. A cancelled find still takes the notification down.
     */
    suspend fun find(device: BleSensorDevice, stop: Deferred<Unit>): Boolean = try {
        sessions.use(device, RadioLeaseOwner.FIND) { session -> wakes.awake { buzz(session, stop) } }
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        FitbitLog.log("find: not found, ${error::class.simpleName}")
        false
    }

    private suspend fun buzz(session: FitbitSession, stop: Deferred<Unit>) = coroutineScope {
        val sent = ConcurrentHashMap.newKeySet<Int>()
        var shown: Int? = null
        // Listening before the first is sent, so an answer that comes at once is not missed.
        val pressed = async(start = CoroutineStart.UNDISPATCHED) { session.answers.first { it.record in sent } }
        try {
            withTimeoutOrNull(LASTS) {
                val buzzing = launch {
                    while (true) {
                        shown?.let { takeDown(session, it) }
                        val record = records.next()
                        sent += record
                        shown = record
                        session.show(record, notification())
                        delay(EVERY)
                    }
                }
                val found = select {
                    stop.onAwait { false }
                    pressed.onAwait { true }
                }
                buzzing.cancel()
                FitbitLog.log("find: stopped on the ${if (found) "tracker" else "phone"}")
                // The button took it down.
                if (found) shown = null
            }
        } finally {
            pressed.cancel()
            withContext(NonCancellable) { shown?.let { runCatching { takeDown(session, it) } } }
        }
    }

    /** One the wearer swiped away is gone from the tracker already, which then refuses this. */
    private suspend fun takeDown(session: FitbitSession, record: Int) = try {
        session.takeDown(listOf(record))
    } catch (_: FitbitRefusalException) {
        Unit
    }

    private fun notification() = FitbitNotification(
        appId = APP,
        appName = null,
        title = texts.findTitle,
        subtitle = null,
        text = texts.findBody,
        postedAt = now().epochSecond,
        kind = FitbitNotificationKind.OTHER,
        clear = texts.found,
    )

    private companion object {
        /** What the tracker is told it is from. */
        const val APP = "tech.mmarca.openwatch.find"

        /** Longer than a tracker buzzes for one. */
        val EVERY = 4.seconds
        val LASTS = 1.minutes
    }
}
