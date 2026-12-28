package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** No session was tried: no key is kept for the tracker, or the one kept can no longer be opened. */
class FitbitKeyMissingException : Exception("no key is kept for the tracker")

/**
 * The session with each tracker, one however many use it: a sync tapped on the device screen runs
 * in the session the screen's live heart rate already has, or is opening, rather than waiting for
 * a radio that is not let go of. It is up from the first user to the last.
 */
@Singleton
class FitbitSessions @Inject constructor(
    private val radio: FitbitRadio,
    private val store: FitbitStore,
    private val registry: DeviceRegistry,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private class Shared {
        val session = CompletableDeferred<FitbitSession>()
        var users = 0

        /** Those of the [users] that wait for nothing. */
        var resting = 0
        var transport: FitbitTransport? = null
        lateinit var link: Job

        /** The link goes slowly while nobody who uses it is in a hurry. Called under the lock. */
        fun pace() {
            if (users > 0) transport?.rest(resting == users)
        }
    }

    /** The sessions up or opening, and the last link of each tracker, which the next waits out. Both under this map's lock. */
    private val open = mutableMapOf<String, Shared>()
    private val links = mutableMapOf<String, Job>()

    private val _connections = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** Whether each tracker's session is up now, by device id. */
    val connections: StateFlow<Map<String, Boolean>> = _connections.asStateFlow()

    /**
     * Runs [body] with [device]'s session, opened if it is not up, holding the radio as [owner].
     * Fails with what kept it from opening; a session lost under [body] fails its next request.
     * One that is [resting] uses it now and then, and leaves the link slow while no other user is not.
     */
    suspend fun <T> use(device: BleSensorDevice, owner: String, resting: Boolean = false, body: suspend (FitbitSession) -> T): T {
        val shared = synchronized(open) {
            // In the map before its link starts: one that fails at once takes itself out again.
            val shared = open[device.id] ?: Shared().also {
                open[device.id] = it
                it.link = connect(device, owner, it)
            }
            shared.also {
                it.users++
                if (resting) it.resting++
                it.pace()
            }
        }
        try {
            return body(shared.session.await())
        } finally {
            synchronized(open) {
                if (resting) shared.resting--
                shared.users--
                shared.pace()
                if (shared.users == 0) {
                    open.remove(device.id, shared)
                    shared.link.cancel()
                }
            }
        }
    }

    /** Ends [deviceId]'s session whoever uses it, as the tracker is removed or paired again. Returns once its link is closed. */
    suspend fun end(deviceId: String) {
        synchronized(open) {
            open.remove(deviceId)
            links.remove(deviceId)
        }?.cancelAndJoin()
        _connections.update { it - deviceId }
    }

    /** Asks the tracker what it is, and keeps its battery, its firmware and whether its clock is wrong. An answer that cannot be read leaves them as they were. */
    suspend fun readInfo(deviceId: String, session: FitbitSession) {
        val info = try {
            session.deviceInfo()
        } catch (error: FitbitAnswerException) {
            FitbitLog.log("about itself: ${error.message}")
            return
        }
        info.batteryPercent?.let { registry.updateBatteryLevel(deviceId, it) }
        info.firmware?.let { store.putFirmware(deviceId, it) }
        store.putClockWrong(deviceId, info.isClockWrong(Instant.now().epochSecond))
    }

    /** Asks the tracker what it measures, and keeps whether it refused to say. */
    suspend fun measured(deviceId: String, session: FitbitSession): FitbitLiveActivity = try {
        session.liveActivity().also { store.putUnmeasured(deviceId, false) }
    } catch (error: FitbitRefusalException) {
        store.putUnmeasured(deviceId, true)
        throw error
    }

    /** The link [shared] lives on, once the tracker's link before is closed. Called under the lock. */
    private fun connect(device: BleSensorDevice, owner: String, shared: Shared): Job {
        val before = links[device.id]
        return scope.launch {
            try {
                // The link before may still be closing: two to one tracker would share its answers.
                before?.join()
                val key = store.key(device.id) ?: throw FitbitKeyMissingException()
                radio.withTransport(device.address, owner) { transport ->
                    FitbitSession.open(transport, listOf(key), log = FitbitLog::log) { session ->
                        store.putRefused(device.id, false)
                        _connections.update { it + (device.id to true) }
                        shared.session.complete(session)
                        synchronized(open) {
                            shared.transport = transport
                            shared.pace()
                        }
                        awaitCancellation()
                    }
                }
            } catch (error: CancellationException) {
                shared.session.completeExceptionally(FitbitSessionLostException("the session was ended"))
                throw error
            } catch (error: Exception) {
                FitbitLog.log("session over: ${error::class.simpleName}, ${(error as? FitbitException)?.message ?: "the link"}")
                if (error is FitbitKeyRefusedException || error is FitbitNoKeyException) store.putRefused(device.id, true)
                shared.session.completeExceptionally(error)
            } finally {
                synchronized(open) { open.remove(device.id, shared) }
                _connections.update { if (device.id in it) it + (device.id to false) else it }
            }
        }.also { links[device.id] = it }
    }
}
