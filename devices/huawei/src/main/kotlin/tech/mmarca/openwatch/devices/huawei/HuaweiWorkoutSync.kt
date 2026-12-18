package tech.mmarca.openwatch.devices.huawei

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.Vo2MaxRecord
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.data.repository.HealthRecordStore
import tech.mmarca.openwatch.data.repository.contract.ActivityRepository
import tech.mmarca.openwatch.data.repository.insertNewer
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.devices.core.sync.HealthSeries
import tech.mmarca.openwatch.devices.core.sync.SkipReason
import tech.mmarca.openwatch.devices.core.sync.SkippedSeries
import tech.mmarca.openwatch.devices.core.sync.SyncTally
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.healthconnect.HealthConnectReads

/**
 * A band's workouts into Health Connect: those that started after the newest one written (or in
 * the last [HuaweiDaySync.FIRST_SYNC]), each with its totals and samples, as exercise sessions
 * with their series, down the same activity write the app's other watches use, and each one's
 * VO2 max. The cursor moves only past what was written: a workout held back for a missing grant
 * is fetched again once it is given. With none listed it moves to a day back.
 */
@Singleton
class HuaweiWorkoutSync(
    private val store: HuaweiStore,
    private val activities: ActivityRepository,
    private val records: HealthRecordStore,
    private val healthConnect: HealthConnectReads,
    private val now: () -> Instant,
    private val zone: () -> ZoneId,
) {
    @Inject
    constructor(store: HuaweiStore, activities: ActivityRepository, records: HealthRecordStore, healthConnect: HealthConnectReads) :
        this(store, activities, records, healthConnect, Instant::now, ZoneId::systemDefault)

    private val log = DeviceLog("Huawei")

    fun applies(capabilities: HuaweiCapabilities): Boolean = capabilities.supports(HuaweiWorkouts.SERVICE, HuaweiWorkouts.COUNT)

    suspend fun sync(device: BleSensorDevice, link: HuaweiLink, capabilities: HuaweiCapabilities): HuaweiDayOutcome {
        val end = now()
        val start = store.workoutCursor(device.id)?.plus(1) ?: end.minus(HuaweiDaySync.FIRST_SYNC).epochSecond
        val workouts = HuaweiWorkouts(link)
        val listed = workouts.list(start, end.epochSecond)
        if (listed.isEmpty()) {
            // None: the next sync asks from a day back (a workout still running is listed once it
            // ends), not the whole first window again, which a band with none refuses range by range.
            val dayBack = end.minus(OVERLAP).epochSecond
            if (dayBack > start) store.putWorkoutCursor(device.id, dayBack - 1)
            return HuaweiDayOutcome(emptyMap(), emptySet())
        }
        val newSteps = capabilities.supports(HuaweiWorkouts.SERVICE, HuaweiWorkouts.CAPABILITY) && workouts.countsStepsNewWay()
        val fetched = listed.mapNotNull { index ->
            val totals = workouts.totals(index.number) ?: return@mapNotNull null
            val samples = (0 until index.sampleBlocks).flatMap { block -> workouts.samples(index.number, block, newSteps) }
            HuaweiWorkoutImport.request(totals, samples, device.idSalt)?.let { totals to it }
        }
        if (fetched.isEmpty()) return HuaweiDayOutcome(emptyMap(), emptySet())
        val missing = fetched.flatMapTo(sortedSetOf()) { (_, request) -> activities.activityWritePermissions(request) } - healthConnect.grantedPermissions()
        if (missing.isNotEmpty()) {
            log.log("${fetched.size} workout(s) held back, ${missing.size} grant(s) missing")
            return HuaweiDayOutcome(emptyMap(), setOf(SkippedSeries(HealthSeries.WORKOUTS, SkipReason.PERMISSION, missing)))
        }
        activities.writeActivityEntries(fetched.map { it.second })
        val bandDevice = HuaweiDayImport.device(device.bluetoothName, store.bandInfo(device.id)?.name)
        val skipped = mutableSetOf<SkippedSeries>()
        val vo2 = fetched.mapNotNull { (totals, _) -> HuaweiWorkoutImport.vo2(totals, zone(), device.idSalt, bandDevice) }
        if (vo2.isNotEmpty()) {
            if (VO2_WRITE in healthConnect.grantedPermissions()) records.insertNewer(vo2) else skipped += SkippedSeries(HealthSeries.RECORDS, SkipReason.PERMISSION, setOf(VO2_WRITE))
        }
        store.putWorkoutCursor(device.id, fetched.maxOf { it.first.startEpochSecond })
        log.log("${fetched.size} workout(s) written")
        return HuaweiDayOutcome(mapOf(SyncTally.WORKOUTS to fetched.size), skipped)
    }

    private companion object {
        val OVERLAP: java.time.Duration = java.time.Duration.ofDays(1)
        val VO2_WRITE = HealthPermission.getWritePermission(Vo2MaxRecord::class)
    }
}
