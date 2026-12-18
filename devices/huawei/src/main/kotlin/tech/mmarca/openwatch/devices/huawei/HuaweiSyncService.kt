package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.devices.core.RadioLeaseBusyException
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPhase
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncProgress
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncResult
import tech.mmarca.openwatch.devices.core.sync.SyncFailure
import tech.mmarca.openwatch.devices.core.sync.SyncTrigger
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * A band's sync: a session under the key its pairing left, the band's clock set, its battery
 * and what it is read, and what it can do asked again when its software changed.
 */
@Singleton
class HuaweiSyncService(
    private val registry: DeviceRegistry,
    private val store: HuaweiStore,
    private val sessions: HuaweiSessions,
    private val now: () -> Instant,
    private val zone: () -> ZoneId,
) : DeviceSyncPort {

    @Inject
    constructor(registry: DeviceRegistry, store: HuaweiStore, sessions: HuaweiSessions) :
        this(registry, store, sessions, Instant::now, ZoneId::systemDefault)

    private val log = DeviceLog("Huawei")

    override fun canSync(device: BleSensorDevice): Boolean = device.integration == HuaweiWatches.INTEGRATION

    override suspend fun sync(
        device: BleSensorDevice,
        trigger: SyncTrigger,
        onProgress: ((DeviceSyncProgress) -> Unit)?,
    ): DeviceSyncResult = try {
        onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.HANDSHAKE))
        sessions.open(device, RadioLeaseOwner.SYNC) { link -> run(device, link) }
    } catch (error: CancellationException) {
        throw error
    } catch (_: RadioLeaseBusyException) {
        DeviceSyncResult.Failed(SyncFailure.RadioBusy)
    } catch (_: HuaweiNotPairedException) {
        DeviceSyncResult.Failed(PAIR_AGAIN)
    } catch (_: SecurityException) {
        DeviceSyncResult.Failed(SyncFailure.BluetoothPermission)
    } catch (error: HuaweiUnreachableException) {
        log.log("sync: band out of reach")
        DeviceSyncResult.Failed(SyncFailure.Unreachable)
    } catch (error: HuaweiBandBusyException) {
        DeviceSyncResult.Failed(SyncFailure.Interrupted)
    } catch (error: HuaweiProtocolException) {
        // A dropped link, a band gone silent, or an answer that does not read: worth another try.
        log.log("sync ended: ${error::class.simpleName}")
        DeviceSyncResult.Failed(SyncFailure.Interrupted)
    } catch (error: Exception) {
        DeviceSyncResult.Failed(SyncFailure.Unknown(error))
    }

    private suspend fun run(device: BleSensorDevice, link: HuaweiLink): DeviceSyncResult {
        val config = HuaweiDeviceConfig(link)
        val at = now()
        config.setClock(at.epochSecond, zone().rules.getOffset(at))
        val battery = config.battery()
        battery.percent?.let { registry.updateBatteryLevel(device.id, it) }
        store.putCharging(device.id, battery.charging)
        val info = config.bandInfo()
        store.putBandInfo(device.id, info)
        if (store.capabilitiesSoftware(device.id) != info.softwareVersion) {
            store.putCapabilities(device.id, config.capabilities(), info.softwareVersion)
            log.log("capabilities asked again for new software")
        }
        registry.markSynced(device.id, now())
        return DeviceSyncResult.Succeeded()
    }

    private companion object {
        val PAIR_AGAIN = SyncFailure.Described(R.string.huawei_sync_pair_again)
    }
}
