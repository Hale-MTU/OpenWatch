package tech.mmarca.openwatch.devices.fitbit

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import tech.mmarca.openwatch.core.performance.runSuspendCatching
import tech.mmarca.openwatch.data.repository.contract.DeviceStateRepository
import tech.mmarca.openwatch.devices.core.DeviceFamily
import tech.mmarca.openwatch.devices.core.DeviceFeature
import tech.mmarca.openwatch.devices.core.LiveReading
import tech.mmarca.openwatch.devices.core.pairing.WatchPairingPort
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The Fitbit trackers that speak over Gattlink, as one family. A tracker is paired in the
 * add-a-watch flow with the key its wearer brings ([OnboardFitbitTrackerUseCase]), streams its
 * heart rate and steps while someone looks ([FitbitLiveStream]), is synced on a tap, on the
 * schedule and over OpenLink ([FitbitSyncService]), is recorded all day for a wearer who has
 * it so ([FitbitRecorder]), and for one who wants them shows the phone's notifications
 * ([FitbitNotificationRelay]) and CoMaps' directions ([FitbitDirectionsRelay]), and has the phone's
 * GPS for its workouts ([FitbitGpsRelay]).
 */
@Singleton
class FitbitDeviceFamily @Inject constructor(
    private val state: DeviceStateRepository,
    private val pairingPort: WatchPairingPort,
    private val sessions: FitbitSessions,
    private val live: FitbitLiveStream,
    private val recorder: FitbitRecorder,
    private val notifications: FitbitNotificationRelay,
    private val gps: FitbitGpsRelay,
    private val directions: FitbitDirectionsRelay,
) : DeviceFamily {

    override val id: String = FitbitTrackers.FAMILY_ID

    override fun owns(device: BleSensorDevice): Boolean = device.integration == FitbitTrackers.INTEGRATION

    override fun features(device: BleSensorDevice): Set<DeviceFeature> =
        setOf(
            DeviceFeature.SYNC,
            DeviceFeature.SCHEDULED_SYNC,
            DeviceFeature.LIVE_HEART_RATE,
            DeviceFeature.LIVE_STEPS,
            DeviceFeature.NIGHT_ESTIMATED,
        )

    override fun liveReadings(device: BleSensorDevice): Flow<LiveReading> = live.readings(device)

    override val connections: Flow<Map<String, Boolean>> = sessions.connections

    /** The row is gone already: its session, its key and what else was kept, and the association. Records in Health Connect stay. */
    override suspend fun forget(device: BleSensorDevice, deleteHistory: Boolean) {
        live.forget(device.id)
        recorder.forget(device.id)
        notifications.forget(device.id)
        gps.forget(device.id)
        directions.forget(device.id)
        sessions.end(device.id)
        state.forget(device.id)
        runSuspendCatching { pairingPort.disassociateCompanion(device.address) }
    }
}
