package tech.mmarca.openwatch.devices.wearos

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import tech.mmarca.openwatch.wearlink.WearLinkSince

class WearSeriesPageTest {

    @Test
    fun `a page is a byte budget, so short lines take fewer pages than sleep minutes`() {
        assertEquals(400, WearOsSeries.SLEEP_MINUTES.pageLines)
        assertEquals(WearLinkSince.MAX_LIMIT, WearOsSeries.HEART_RATE.pageLines)
        assertTrue(WearOsSeries.ALL.all { it.pageLines in 1..WearLinkSince.MAX_LIMIT })
        assertTrue(WearOsSeries.ALL.all { it.pageLines * it.lineBytes <= WearSeries.PAGE_BYTES })
    }
}
