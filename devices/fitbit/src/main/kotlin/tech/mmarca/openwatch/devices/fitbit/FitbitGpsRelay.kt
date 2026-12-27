package tech.mmarca.openwatch.devices.fitbit

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.devices.core.location.PhoneFix
import tech.mmarca.openwatch.devices.core.location.PhoneGps
import tech.mmarca.openwatch.devices.core.location.PhoneGpsStanding
import tech.mmarca.openwatch.devices.core.location.PhoneGpsUse
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The phone's GPS for a tracker's workout. A tracker whose switch is on ([FitbitStore.lendsGps])
 * has its link held ([FitbitHold]), as it can ask only over one. From when a workout on it asks for
 * the phone's position to when it no longer does, or the link drops, the phone's GPS is read
 * ([PhoneGps]) and each fix sent to it. Nothing is kept.
 *
 * A workout the link dropped under goes on at the next link if the tracker says it still wants the
 * position ([FitbitEvent.POSITION_WANTED]), as its vendor's app has it; the same word at any other
 * time starts nothing.
 */
@Singleton
class FitbitGpsRelay @Inject constructor(
    private val store: FitbitStore,
    private val gps: PhoneGps,
    hold: FitbitHold,
) {
    /** The trackers whose link dropped under a workout that asked. */
    private val interrupted: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val lending = hold.Purpose("fitbit-gps", wanted = { store.lendsGps(it.id) }, held = ::lend)

    fun start() = lending.start()

    /** The tracker's switch, or the location permission, changed. */
    fun setLent(deviceId: String, lent: Boolean) {
        store.putLendsGps(deviceId, lent)
        if (!lent) interrupted -= deviceId
        lending.lookAgain()
    }

    /** Ends it for a tracker that is removed. */
    suspend fun forget(deviceId: String) {
        lending.forget(deviceId)
        interrupted -= deviceId
    }

    private suspend fun lend(device: BleSensorDevice, session: FitbitSession, settled: suspend () -> Unit): Nothing {
        var asked = false
        session.tell(standing())
        settled()
        try {
            coroutineScope {
                launch {
                    session.awaitEnd()
                    throw FitbitSessionLostException("the session is over")
                }
                merge(session.positionAsks, session.goesOn(device.id)).distinctUntilChanged().collectLatest { asks ->
                    asked = asks
                    interrupted -= device.id
                    if (asks) sendPositions(session)
                }
                awaitCancellation()
            }
        } catch (lost: FitbitSessionLostException) {
            if (asked) interrupted += device.id
            throw lost
        } finally {
            session.tell(null)
        }
    }

    /** Says yes once if the workout the link dropped under still wants the position; a call for a sync instead says it is over. */
    private fun FitbitSession.goesOn(deviceId: String): Flow<Boolean> = events.transform { event ->
        when (event) {
            FitbitEvent.POSITION_WANTED -> if (interrupted.remove(deviceId)) {
                FitbitLog.log("gps: the workout goes on")
                emit(true)
            }
            FitbitEvent.SYNC_WANTED -> interrupted -= deviceId
            else -> {}
        }
    }

    /** Sends the phone's position as it is found, until cancelled. */
    private suspend fun sendPositions(session: FitbitSession) {
        val standing = gps.standing()
        session.tell(standing())
        if (standing == PhoneGpsStanding.NOT_PERMITTED) {
            FitbitLog.log("gps: asked for, but the location is not permitted")
            return
        }
        val use = PhoneGpsUse(CHANNEL_ID, R.string.fitbit_gps_channel, R.string.fitbit_gps_notification, FitbitLog::log) { session.tell(it.position()) }
        FitbitLog.log("gps: the phone's position goes to the tracker")
        gps.start(use)
        try {
            awaitCancellation()
        } finally {
            gps.stop(use)
            FitbitLog.log("gps: no longer")
        }
    }

    private fun standing(): FitbitPosition = when (gps.standing()) {
        PhoneGpsStanding.READY -> FitbitPosition.NotFound
        PhoneGpsStanding.SWITCHED_OFF -> FitbitPosition.SwitchedOff
        PhoneGpsStanding.NOT_PERMITTED -> FitbitPosition.NotPermitted
    }

    private fun PhoneFix.position() = FitbitPosition.At(timeMillis, latitude, longitude, altitude, accuracy)

    private companion object {
        /** Stored by Android with what the wearer set for it: do not change it. */
        const val CHANNEL_ID = "fitbit_workout_gps"
    }
}
