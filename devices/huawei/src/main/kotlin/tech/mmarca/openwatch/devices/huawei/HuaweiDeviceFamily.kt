package tech.mmarca.openwatch.devices.huawei

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import tech.mmarca.openwatch.core.performance.runSuspendCatching
import tech.mmarca.openwatch.data.repository.contract.DeviceStateRepository
import tech.mmarca.openwatch.devices.core.DeviceFamily
import tech.mmarca.openwatch.devices.core.DeviceFeature
import tech.mmarca.openwatch.devices.core.pairing.WatchPairingPort
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The Huawei bands and watches of the plain Huawei protocol, as one family. A band is paired in
 * the add-a-watch flow ([OnboardHuaweiWatchUseCase]) and synced on a tap, on the schedule and over
 * OpenLink ([HuaweiSyncService]).
 */
@Singleton
class HuaweiDeviceFamily @Inject constructor(
    private val state: DeviceStateRepository,
    private val pairingPort: WatchPairingPort,
    private val held: HuaweiHeldLinks,
) : DeviceFamily {

    override val id: String = HuaweiWatches.FAMILY_ID

    override fun owns(device: BleSensorDevice): Boolean = device.integration == HuaweiWatches.INTEGRATION

    override fun features(device: BleSensorDevice): Set<DeviceFeature> = setOf(DeviceFeature.SYNC, DeviceFeature.SCHEDULED_SYNC)

    /** Up while a link is held open to the band. */
    override val connections: Flow<Map<String, Boolean>> = held.connected

    /**
     * The row is gone already: its key and what else was kept, and the association. The Android
     * bond stays, as the wearer may have made it in Android's settings; the band keeps the
     * pairing until it is reset. Records in Health Connect stay.
     */
    override suspend fun forget(device: BleSensorDevice, deleteHistory: Boolean) {
        state.forget(device.id)
        runSuspendCatching { pairingPort.disassociateCompanion(device.address) }
    }
}
