package tech.mmarca.openwatch.healthconnect

import androidx.health.connect.client.records.Record
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import tech.mmarca.openwatch.data.repository.timeSpan

/**
 * What OpenWatch wrote to Health Connect: the record types (class names without "Record", as
 * OpenLink names them) and the time they cover. Never a value. Inserts only: a deletion (a weigh-in
 * the wearer removes, a stale estimate replaced) is not announced, so a client that relies on it
 * reads again at its own times.
 */
data class HealthConnectWrite(val recordTypes: Set<String>, val from: Instant, val to: Instant) {

    operator fun plus(other: HealthConnectWrite) =
        HealthConnectWrite(recordTypes + other.recordTypes, minOf(from, other.from), maxOf(to, other.to))

    companion object {
        /** Null for no records. The names survive R8: `proguard-rules.pro` keeps them. */
        fun of(records: List<Record>, now: Instant = Instant.now()): HealthConnectWrite? {
            if (records.isEmpty()) return null
            val types = records.mapNotNullTo(mutableSetOf()) { it::class.simpleName?.removeSuffix("Record") }
            if (types.isEmpty()) return null
            // A type whose time is not known (a new one not in `timeSpan`) covers the moment of the write.
            val spans = records.map { it.timeSpan() }
            return HealthConnectWrite(types, spans.minOf { it?.start ?: now }, spans.maxOf { it?.endInclusive ?: now })
        }
    }
}

/** Every successful insert of this app, for the apps connected over OpenLink to read again. */
@Singleton
class HealthConnectWrites @Inject constructor() {

    private val _written = MutableSharedFlow<HealthConnectWrite>(extraBufferCapacity = 64)

    val written: SharedFlow<HealthConnectWrite> = _written.asSharedFlow()

    /** What the buffer had no room for: merged into the next write, so an overflow coarsens a tell and loses no type. */
    private var overflow: HealthConnectWrite? = null

    @Synchronized
    fun report(records: List<Record>) {
        val write = HealthConnectWrite.of(records) ?: return
        val merged = overflow?.plus(write) ?: write
        overflow = if (_written.tryEmit(merged)) null else merged
    }
}
