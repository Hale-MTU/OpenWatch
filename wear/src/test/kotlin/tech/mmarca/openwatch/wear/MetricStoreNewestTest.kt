package tech.mmarca.openwatch.wear

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wearlink.WearLinkProtocol.HeartRateSample

@RunWith(AndroidJUnit4::class)
class MetricStoreNewestTest {

    private val store = MetricStore(ApplicationProvider.getApplicationContext(), name = null)

    @After
    fun close() = store.close()

    @Test
    fun `a limit cuts the oldest rows and the rest come oldest first`() {
        store.putAll(WearMetrics.HEART_RATE, (1..10).map { HeartRateSample(it * 10_000L, 60 + it) })

        val newest = store.newest(WearMetrics.HEART_RATE, 0L, limit = 3)

        assertEquals(listOf(68, 69, 70), newest.map { it.bpm })
    }

    @Test
    fun `rows not newer than the bound are left out`() {
        store.putAll(WearMetrics.HEART_RATE, (1..10).map { HeartRateSample(it * 10_000L, 60 + it) })

        val newest = store.newest(WearMetrics.HEART_RATE, 80_000L, limit = 100)

        assertEquals(listOf(69, 70), newest.map { it.bpm })
    }
}
