package tech.mmarca.openwatch.devices.fitbit

import java.time.Duration as Span
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.pairing.CompanionPresenceObserver
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * Holds the trackers' links, at rest, for what goes on all day: each [Purpose] says for which
 * trackers, and what is done with the session. Those of one tracker share it ([FitbitSessions]).
 *
 * A link that drops is dialled again: soon after one that lasted, less and less often while dials
 * fail, and at once when Android says the tracker is near. One whose key is refused is left alone
 * until it is paired again.
 */
@Singleton
class FitbitHold(
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val sessions: FitbitSessions,
    private val wakes: FitbitWakes,
    private val scope: CoroutineScope,
    private val now: () -> Instant,
) : CompanionPresenceObserver {

    @Inject
    constructor(registry: DeviceRegistry, store: FitbitStore, sessions: FitbitSessions, wakes: FitbitWakes, @ApplicationScope scope: CoroutineScope) :
        this(registry, store, sessions, wakes, scope, Instant::now)

    private val near = MutableSharedFlow<String>(extraBufferCapacity = 8)

    override fun onCompanionDeviceAppeared(address: String) {
        near.tryEmit(address.uppercase())
    }

    /**
     * One thing the links are held for, as [owner] of the radio: for each tracker that is [wanted],
     * [held] runs with its session until that is lost, again and again. It calls the last thing it is
     * given once it is past what the phone must stay awake for. [lost] runs each time there is no
     * session any more, or none was had.
     */
    inner class Purpose(
        private val owner: String,
        private val wanted: (BleSensorDevice) -> Boolean,
        private val lost: suspend (BleSensorDevice) -> Unit = {},
        private val held: suspend (BleSensorDevice, FitbitSession, suspend () -> Unit) -> Nothing,
    ) {
        private val holding = mutableMapOf<String, Job>()

        /** Counts the times something changed that [wanted] goes by, so that the trackers are looked through again. */
        private val changes = MutableStateFlow(0)

        /** Follows the registry and what is [wanted]: a link is held from when it is until it is not. */
        fun start() {
            scope.launch {
                combine(registry.devicesFlow, changes) { devices, _ -> devices }.collect(::follow)
            }
        }

        /** What is [wanted] may have changed. */
        fun lookAgain() = changes.update { it + 1 }

        /** Ends it for a tracker that is removed. Returns once [held] has. */
        suspend fun forget(deviceId: String) {
            synchronized(holding) { holding.remove(deviceId) }?.cancelAndJoin()
        }

        private fun follow(devices: List<BleSensorDevice>) = synchronized(holding) {
            val now = devices.filter { it.integration == FitbitTrackers.INTEGRATION && it.enabled && wanted(it) }.associateBy { it.id }
            for (id in holding.keys - now.keys) holding.remove(id)?.cancel()
            for ((id, device) in now) {
                if (holding[id]?.isActive != true) holding[id] = scope.launch { holdWhileWanted(device) }
            }
        }

        private suspend fun holdWhileWanted(device: BleSensorDevice) {
            var pause = SHORTEST_PAUSE
            while (!store.isRefused(device.id) && store.key(device.id) != null) {
                val began = now()
                try {
                    hold(device)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    FitbitLog.log("not held: ${error::class.simpleName}")
                }
                lost(device)
                if (Span.between(began, now()).toKotlinDuration() > LASTED) {
                    pause = SHORTEST_PAUSE
                    // The tracker was here a moment ago, so it is worth waking the phone for.
                    awaitNear(device, SHORTEST_PAUSE, wake = true)
                } else {
                    awaitNear(device, pause, wake = false)
                    pause = minOf(pause * 2, LONGEST_PAUSE)
                }
            }
        }

        /** Runs [held] over one session, until it is lost. */
        private suspend fun hold(device: BleSensorDevice): Nothing = coroutineScope {
            val settled = CompletableDeferred<Unit>()
            val opening = launch { wakes.awake { settled.await() } }
            sessions.use(device, owner, resting = true) { session ->
                held(device, session) {
                    settled.complete(Unit)
                    opening.join()
                }
            }
        }
    }

    /** Returns after [pause], in the phone's sleep too with [wake], or once Android says [device] is near. */
    private suspend fun awaitNear(device: BleSensorDevice, pause: Duration, wake: Boolean) {
        val address = device.address.uppercase()
        if (!wake) {
            withTimeoutOrNull(pause) { near.first { it == address } }
            return
        }
        coroutineScope {
            val appeared = launch { near.first { it == address } }
            val passed = launch { wakes.after(pause) {} }
            select {
                appeared.onJoin {}
                passed.onJoin {}
            }
            coroutineContext.cancelChildren()
        }
    }

    private companion object {
        val SHORTEST_PAUSE = 30.seconds
        val LONGEST_PAUSE = 5.minutes
        val LASTED = 1.minutes
    }
}
