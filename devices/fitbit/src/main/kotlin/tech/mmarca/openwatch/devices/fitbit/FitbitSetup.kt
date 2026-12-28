package tech.mmarca.openwatch.devices.fitbit

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The setup of a tracker that was reset, which only its vendor's servers can end: [request] is what
 * the tracker has for them, and [finish] writes what they answered. The app reads neither, and has
 * no way to the servers: whoever carries the two brings the answer back.
 */
@Singleton
class FitbitSetup @Inject constructor(private val sessions: FitbitSessions) {

    suspend fun request(device: BleSensorDevice): ByteArray = sessions.use(device, RadioLeaseOwner.SYNC) { it.syncRequest() }

    /** Writes [answer] to the tracker. True once it says what it measures, which one still in its setup refuses to. */
    suspend fun finish(device: BleSensorDevice, answer: ByteArray): Boolean {
        try {
            sessions.use(device, RadioLeaseOwner.SYNC) { it.putSyncAnswer(answer) }
        } catch (error: FitbitSessionLostException) {
            // It may start over on what it was given. Whether it did is asked below.
            FitbitLog.log("setup: ${error.message}")
        }
        repeat(TRIES) {
            delay(PAUSE)
            try {
                sessions.use(device, RadioLeaseOwner.SYNC) { sessions.measured(device.id, it) }
                return true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                FitbitLog.log("setup: not measuring yet, ${error::class.simpleName}")
            }
        }
        return false
    }

    private companion object {
        const val TRIES = 4
        val PAUSE = 5.seconds
    }
}
