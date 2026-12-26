package tech.mmarca.openwatch.devices.fitbit

import kotlin.time.Duration
import kotlinx.coroutines.delay

/** A phone that never sleeps: its waits are the test's own time. */
class FakeFitbitWakes : FitbitWakes {
    override suspend fun <T> awake(body: suspend () -> T): T = body()

    override suspend fun <T> after(pause: Duration, body: suspend () -> T): T {
        delay(pause)
        return body()
    }
}
