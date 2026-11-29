package tech.mmarca.openwatch.link

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tech.mmarca.openlink.OpenLinkDataWritten
import tech.mmarca.openwatch.healthconnect.HealthConnectWrite

/**
 * The writes as OpenLink's `onDataWritten`: the first write of a burst is told at once, and what
 * follows it within [window] as one more tell when the window ends, so a sync that inserts page
 * after page tells a client twice, not per page. The first goes at once because a scheduled
 * sync ends as it writes its last page and the phone may suspend right after: a wait that starts
 * after the last write would run hours late, or never. A fixed window, not a quiet period, so a
 * long sync is told every [window] and never starves. No device: a burst may mix the watch's and
 * the scale's records. Deletions are not announced (`HealthConnectWrites` reports inserts only).
 */
internal fun Flow<HealthConnectWrite>.asDataWritten(window: Duration = DATA_WRITTEN_WINDOW): Flow<OpenLinkDataWritten> = channelFlow {
    // One per collector. The window's job and the collection both touch these: under the lock.
    val lock = Mutex()
    var pending: HealthConnectWrite? = null
    var open: Job? = null
    collect { write ->
        val first = lock.withLock {
            if (open == null) {
                open = launch {
                    delay(window)
                    lock.withLock {
                        pending?.let { send(it.told()) }
                        pending = null
                        open = null
                    }
                }
                true
            } else {
                pending = pending?.plus(write) ?: write
                false
            }
        }
        if (first) send(write.told())
    }
}

private fun HealthConnectWrite.told() = OpenLinkDataWritten(recordTypes, from.toEpochMilli(), to.toEpochMilli())

private val DATA_WRITTEN_WINDOW = 5.seconds
