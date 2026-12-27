package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.mmarca.openwatch.comaps.CoMapsGuidanceFeed
import tech.mmarca.openwatch.comaps.CoMapsGuidanceNotice
import tech.mmarca.openwatch.comaps.CoMapsGuidancePolicy
import tech.mmarca.openwatch.comaps.CoMapsGuidancePolicy.Decision
import tech.mmarca.openwatch.comaps.CoMapsNavigationRepository
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.domain.model.CoMapsNavigationState

/**
 * CoMaps' directions on the trackers whose wearer switched them on ([FitbitStore.showsDirections]):
 * one notification, as the tracker's own screen for a map takes what only its vendor's app is known
 * to send. A new turn is sent as a new one, which pops up and buzzes; a distance that shrank goes
 * into the one that is there, without a word ([EVERY]). It is taken down when the guidance ends.
 *
 * The link is held ([FitbitHold]) only while CoMaps guides. Nothing of it is kept.
 */
@Singleton
class FitbitDirectionsRelay(
    private val feed: CoMapsGuidanceFeed,
    private val coMaps: CoMapsNavigationRepository,
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val records: FitbitRecordIds,
    private val wakes: FitbitWakes,
    hold: FitbitHold,
    private val scope: CoroutineScope,
    private val now: () -> Instant,
) {

    @Inject
    constructor(
        feed: CoMapsGuidanceFeed,
        coMaps: CoMapsNavigationRepository,
        registry: DeviceRegistry,
        store: FitbitStore,
        records: FitbitRecordIds,
        wakes: FitbitWakes,
        hold: FitbitHold,
        @ApplicationScope scope: CoroutineScope,
    ) : this(feed, coMaps, registry, store, records, wakes, hold, scope, Instant::now)

    /** The record each tracker was sent last: one the link dropped under is taken down at the next. */
    private val shown = ConcurrentHashMap<String, Int>()

    private val showing = hold.Purpose("fitbit-directions", wanted = { store.showsDirections(it.id) && isGuiding(feed.guidance.value) }, held = ::show)

    fun start() {
        showing.start()
        scope.launch { registry.devicesFlow.collect { ask() } }
        scope.launch { feed.guidance.map(::isGuiding).distinctUntilChanged().collect { showing.lookAgain() } }
    }

    fun setShown(deviceId: String, shows: Boolean) {
        store.putShowsDirections(deviceId, shows)
        ask()
        showing.lookAgain()
    }

    /** Ends it for a tracker that is removed. */
    suspend fun forget(deviceId: String) {
        showing.forget(deviceId)
        shown.remove(deviceId)
    }

    /** CoMaps' own permission, named after the installed flavour; null without a CoMaps installed. */
    fun permissionName(): String? = coMaps.permissionName()

    fun hasPermission(): Boolean = coMaps.hasPermission()

    /** After CoMaps' dialog: the feed is opened anew, as one that was refused hears nothing. */
    fun onPermissionAnswered() = feed.refresh()

    private fun ask() = feed.request(
        CoMapsGuidanceFeed.Reason.TRACKER,
        registry.devices.any { it.integration == FitbitTrackers.INTEGRATION && it.enabled && store.showsDirections(it.id) },
    )

    private fun isGuiding(state: CoMapsNavigationState): Boolean = state is CoMapsNavigationState.Active

    private suspend fun show(device: BleSensorDevice, session: FitbitSession, settled: suspend () -> Unit): Nothing {
        val policy = CoMapsGuidancePolicy(refreshIntervalMillis = EVERY.inWholeMilliseconds)
        try {
            coroutineScope {
                launch {
                    session.awaitEnd()
                    throw FitbitSessionLostException("the session is over")
                }
                takeDown(device, session)
                settled()
                feed.guidance.collect { state ->
                    when (val decision = policy.decide(state, now().toEpochMilli())) {
                        is Decision.Show -> wakes.awake { send(device, session, decision.notice.notice, decision.notice.isNewTurn) }
                        Decision.Withdraw -> wakes.awake { takeDown(device, session) }
                        Decision.Nothing -> Unit
                    }
                }
                awaitCancellation()
            }
        } finally {
            withContext(NonCancellable) { runCatching { takeDown(device, session) } }
        }
    }

    private suspend fun send(device: BleSensorDevice, session: FitbitSession, notice: CoMapsGuidanceNotice, isNewTurn: Boolean) {
        val before = shown[device.id]
        if (isNewTurn || before == null) {
            takeDown(device, session)
            val record = records.next()
            shown[device.id] = record
            if (!unlessRefused { session.show(record, notice.forTracker()) }) shown.remove(device.id, record)
        } else {
            unlessRefused { session.show(before, notice.forTracker(), quietly = true) }
        }
    }

    private suspend fun takeDown(device: BleSensorDevice, session: FitbitSession) {
        val record = shown[device.id] ?: return
        // One the wearer swiped away is gone from the tracker already, which then refuses this.
        unlessRefused { session.takeDown(listOf(record)) }
        shown.remove(device.id, record)
    }

    private suspend fun unlessRefused(request: suspend () -> Unit): Boolean = try {
        request()
        true
    } catch (_: FitbitRefusalException) {
        false
    }

    /** The distance goes first in the text: the tracker's pop-up has the title and the text. */
    private fun CoMapsGuidanceNotice.forTracker() = FitbitNotification(
        appId = APP,
        appName = "CoMaps",
        title = title,
        subtitle = null,
        text = listOf(subtitle, body).filter { it.isNotBlank() }.joinToString("\n"),
        postedAt = now().epochSecond,
        kind = FitbitNotificationKind.OTHER,
        keptSeconds = KEPT.inWholeSeconds,
    )

    private companion object {
        /** What the tracker is told it is from. */
        const val APP = "tech.mmarca.openwatch.directions"

        /** How often a distance that changed is sent. */
        val EVERY = 15.seconds

        /** A direction left on a tracker that went out of reach is of no use for longer. */
        val KEPT = 15.minutes
    }
}
