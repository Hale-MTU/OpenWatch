package tech.mmarca.openwatch.devices.huawei

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.data.repository.HealthRecordStore
import tech.mmarca.openwatch.data.repository.RecordWrite
import tech.mmarca.openwatch.data.repository.contract.HuaweiWellnessRepository
import tech.mmarca.openwatch.data.repository.insertNewer
import tech.mmarca.openwatch.data.repository.partitionByWriteGrant
import tech.mmarca.openwatch.devices.core.sync.HealthSeries
import tech.mmarca.openwatch.devices.core.sync.SkipReason
import tech.mmarca.openwatch.devices.core.sync.SkippedSeries
import tech.mmarca.openwatch.devices.core.sync.SyncTally
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.domain.model.HuaweiWellnessMetric
import tech.mmarca.openwatch.domain.model.HuaweiWellnessSample
import tech.mmarca.openwatch.healthconnect.HealthConnectReads

/**
 * A band's nights into Health Connect: the sleep series as a sequence file from a little before
 * the last night written ([OVERLAP], as a night may have been cut short at the last sync) or
 * [HuaweiDaySync.FIRST_SYNC] back, its nights mapped by [HuaweiSleepImport].
 */
@Singleton
class HuaweiSleepSync(
    private val store: HuaweiStore,
    private val records: HealthRecordStore,
    private val healthConnect: HealthConnectReads,
    private val wellness: HuaweiWellnessRepository,
    private val now: () -> Instant,
    private val zone: () -> ZoneId,
) {
    @Inject
    constructor(store: HuaweiStore, records: HealthRecordStore, healthConnect: HealthConnectReads, wellness: HuaweiWellnessRepository) :
        this(store, records, healthConnect, wellness, Instant::now, ZoneId::systemDefault)

    private val log = HuaweiLog

    /** Whether a band with [capabilities] keeps its nights as a sequence file. */
    fun applies(capabilities: HuaweiCapabilities): Boolean =
        capabilities.supports(FITNESS, TRUSLEEP) && capabilities.expands(SEQUENCE_SLEEP)

    suspend fun sync(device: BleSensorDevice, link: HuaweiLink, capabilities: HuaweiCapabilities): HuaweiDayOutcome {
        val end = now()
        val start = store.sleepCursor(device.id)?.let { Instant.ofEpochSecond(it).minus(OVERLAP) } ?: end.minus(HuaweiDaySync.FIRST_SYNC)
        val file = HuaweiFileDownload(link).download(
            FILE_NAME,
            HuaweiFileType.SEQUENCE_DATA,
            start.epochSecond,
            end.epochSecond,
            dictionary = HuaweiFileDownload.SLEEP_DICTIONARY,
        )
        val nights = HuaweiSleepFile.nights(file, bedTimeFirst = capabilities.expands(BED_TIME))
        if (nights.isEmpty()) {
            log.log("sleep: no night in the range asked, ${file.size} byte(s)")
            return HuaweiDayOutcome(emptyMap(), emptySet())
        }
        wellness.upsert(device.id, nights.flatMap(::figures))
        val all = HuaweiSleepImport.records(nights, zone(), device.idSalt, HuaweiDayImport.device(device.bluetoothName, store.bandInfo(device.id)?.name))
        val (allowed, withheld) = partitionByWriteGrant(all, healthConnect.grantedPermissions())
        val writes = if (allowed.isEmpty()) emptyList() else records.insertNewer(allowed)
        val written = allowed.zip(writes).count { (record, write) -> record is SleepSessionRecord && write == RecordWrite.WRITTEN }
        nights.maxOf { it.recordEnd }.let { store.putSleepCursor(device.id, it) }
        log.log("sleep: ${nights.size} night(s), $written written, ${withheld.size} grant(s) missing")
        return HuaweiDayOutcome(
            written = mapOf(SyncTally.SLEEP_NIGHTS to written),
            skipped = withheld.mapNotNullTo(mutableSetOf()) { permission ->
                when (permission) {
                    SLEEP_WRITE -> SkippedSeries(HealthSeries.RECORDS, SkipReason.PERMISSION, setOf(permission))
                    BREATH_WRITE -> SkippedSeries(HealthSeries.RESPIRATORY_RATE, SkipReason.PERMISSION, setOf(permission))
                    else -> null
                }
            },
        )
    }

    /** The night's figures Health Connect has no type for, over the night's record. */
    private fun figures(night: HuaweiSleepNight): List<HuaweiWellnessSample> {
        val start = Instant.ofEpochSecond(night.recordStart)
        val end = Instant.ofEpochSecond(night.recordEnd)
        return listOfNotNull(
            night.sleepScore?.let { HuaweiWellnessMetric.SLEEP_SCORE to it },
            night.sleepEfficiency?.let { HuaweiWellnessMetric.SLEEP_EFFICIENCY to it },
            night.sleepLatencyMinutes?.let { HuaweiWellnessMetric.SLEEP_LATENCY to it },
            night.wakeCount?.let { HuaweiWellnessMetric.SLEEP_WAKE_COUNT to it },
            night.disturbanceIndex?.let { HuaweiWellnessMetric.SLEEP_BREATHING_DISTURBANCES to it },
        ).map { (metric, value) -> HuaweiWellnessSample(metric, start, end, value.toLong()) }
    }

    private companion object {
        const val FILE_NAME = "sequence_data"
        const val FITNESS = 0x07
        const val TRUSLEEP = 0x16

        /** The ability bits: nights as a sequence file, and a bed time the stages start from. */
        const val SEQUENCE_SLEEP = 143
        const val BED_TIME = 199

        val OVERLAP: Duration = Duration.ofHours(12)
        val SLEEP_WRITE = HealthPermission.getWritePermission(SleepSessionRecord::class)
        val BREATH_WRITE = HealthPermission.getWritePermission(RespiratoryRateRecord::class)
    }
}
