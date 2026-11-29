package tech.mmarca.openwatch.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wear.StepMinuteCounter.Pending
import tech.mmarca.openwatch.wear.StepMinuteCounter.Reading
import tech.mmarca.openwatch.wear.StepMinuteCounter.Stored
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkProtocol.SleepMinute
import tech.mmarca.openwatch.wearlink.WearLinkProtocol.StepMinute

class StepMinuteCounterTest {

    private val minute = 1_791_568_860_000L

    private fun counter(lastAt: Long? = null, lastTotal: Long? = null, latest: StepMinute? = null) =
        StepMinuteCounter(lastTotal?.let { Reading(lastAt ?: minute, it) }, listOfNotNull(latest))

    private fun at(minutes: Int, seconds: Int = 0) = minute + minutes * 60_000L + seconds * 1_000L

    /** A sleep minute that moved [movement] (0 to 30), on the wrist unless [flags] say otherwise. */
    private fun moved(minutes: Int, movement: Int, flags: Int = 0) = SleepMinute(
        epochMillis = at(minutes),
        kind = WearLinkProtocol.MinuteKind.RAW,
        offsetSeconds = 0,
        flags = flags,
        sampleCount = 300,
        movement10 = movement * 10,
        bpm = null,
        heartRateSd10 = null,
        heartRateSamples = 0,
        meanMilliG = intArrayOf(0, 0, 1000),
        sdMilliG = intArrayOf(0, 0, 0),
        zAngleMin = null,
        zAngleMax = null,
        zAngleDelta10 = null,
    )

    /** Sleep minutes [from] until [until], still but for [moving]: minute index to movement. */
    private fun movement(from: Int, until: Int, moving: Map<Int, Int>) = (from until until).map { moved(it, moving[it] ?: 0) }

    @Test
    fun `the first reading of a boot only sets the baseline`() {
        val counter = counter()

        counter.onTotal(minute + 5_000, 12_000)
        assertEquals(emptyList<StepMinute>(), counter.drain())
        counter.onTotal(minute + 20_000, 12_030)
        assertEquals(listOf(StepMinute(minute, 30)), counter.drain())
    }

    @Test
    fun `steps add up within a minute and start again in the next`() {
        val counter = counter(lastTotal = 100)

        counter.onTotal(minute + 10_000, 120)
        counter.onTotal(minute + 59_999, 150)
        assertEquals(listOf(StepMinute(minute, 50)), counter.drain())
        counter.onTotal(minute + 65_000, 155)
        assertEquals(listOf(StepMinute(minute + 60_000, 5)), counter.drain())
    }

    @Test
    fun `a restart inside a minute adds to the stored row instead of replacing it`() {
        val counter = counter(lastAt = minute + 20_000, lastTotal = 500, latest = StepMinute(minute, 40))

        counter.onTotal(minute + 30_000, 507)

        assertEquals(listOf(StepMinute(minute, 47)), counter.drain())
    }

    @Test
    fun `no new steps, or a counter that went back, store nothing`() {
        val counter = counter(lastTotal = 500)

        counter.onTotal(minute, 500)
        counter.onTotal(minute + 1_000, 3)
        assertEquals(emptyList<StepMinute>(), counter.drain())
        counter.onTotal(minute + 2_000, 7)
        assertEquals(listOf(StepMinute(minute, 4)), counter.drain())
    }

    @Test
    fun `a gap of up to two minutes is spread in proportion to time at once`() {
        val counter = counter(lastAt = at(0, 30), lastTotal = 0)

        // 30 s of the first minute, one whole minute, 30 s of the last: 4 parts of 30 s.
        counter.onTotal(at(2, 30), 800)

        assertNull(counter.pending)
        assertEquals(listOf(StepMinute(at(0), 200), StepMinute(at(1), 400), StepMinute(at(2), 200)), counter.drain())
    }

    @Test
    fun `a longer gap waits for the movement, and lands on the minutes that moved`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(20), 330)
        assertEquals(emptyList<StepMinute>(), counter.drain())
        assertEquals(Pending(minute, at(20), 330), counter.pending)

        // A three-minute walk in twenty still minutes.
        val placed = counter.settle(movement(0, 20, mapOf(10 to 30, 11 to 30, 12 to 30)))

        assertEquals(330L, placed)
        assertNull(counter.pending)
        assertEquals(listOf(StepMinute(at(10), 110), StepMinute(at(11), 110), StepMinute(at(12), 110)), counter.drain())
    }

    @Test
    fun `the minutes share by the square of their movement`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(10), 100)
        counter.settle(movement(0, 10, mapOf(2 to 30, 7 to 15)))

        assertEquals(listOf(StepMinute(at(2), 80), StepMinute(at(7), 20)), counter.drain())
    }

    @Test
    fun `a minute takes no more than a runner's cadence, and the others take the rest`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(10), 450)
        counter.settle(movement(0, 10, mapOf(1 to 30, 2 to 30, 3 to 10)))

        val cap = StepMinuteCounter.MAX_SPREAD_STEPS_PER_MINUTE
        assertEquals(listOf(StepMinute(at(1), cap), StepMinute(at(2), cap), StepMinute(at(3), 450 - 2 * cap)), counter.drain())
    }

    @Test
    fun `what the moving minutes cannot hold is spread by time over the span`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(10), 1_000)
        val placed = counter.settle(movement(0, 10, mapOf(4 to 30, 5 to 30)))

        val rows = counter.drain()
        val cap = StepMinuteCounter.MAX_SPREAD_STEPS_PER_MINUTE
        assertEquals(2L * cap, placed)
        assertEquals(1_000, rows.sumOf { it.steps })
        // The 600 left over are 60 a minute.
        assertEquals(cap + 60, rows.single { it.epochMillis == at(4) }.steps)
        assertEquals(60, rows.single { it.epochMillis == at(0) }.steps)
    }

    @Test
    fun `a minute off the wrist or on the charger takes no steps`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(10), 90)
        counter.settle(
            listOf(
                moved(1, 30, flags = WearLinkProtocol.FLAG_OFF_BODY),
                moved(2, 30, flags = WearLinkProtocol.FLAG_CHARGING),
                moved(3, 20),
            ),
        )

        assertEquals(listOf(StepMinute(at(3), 90)), counter.drain())
    }

    @Test
    fun `with no movement known, or none, a long gap is spread in proportion to time`() {
        for (rows in listOf(emptyList(), movement(0, 4, emptyMap()))) {
            val counter = counter(lastAt = at(0, 30), lastTotal = 0)

            // 30 s of the first minute, two whole minutes, 30 s of the last: 6 parts of 30 s.
            counter.onTotal(at(3, 30), 1_200)

            assertEquals(0L, counter.settle(rows))
            assertEquals(
                listOf(StepMinute(at(0), 200), StepMinute(at(1), 400), StepMinute(at(2), 400), StepMinute(at(3), 200)),
                counter.drain(),
            )
        }
    }

    @Test
    fun `a spread by time keeps every step it can place, and only a minute past a sprint is capped`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(10), 1_003)
        counter.settle(emptyList())
        val rows = counter.drain()
        assertEquals(1_003, rows.sumOf { it.steps })
        assertEquals(10, rows.size)

        val sprint = counter(lastAt = minute, lastTotal = 0)
        sprint.onTotal(minute + 30_000, 5_000)
        val row = sprint.drain().single()
        assertEquals(WearLinkProtocol.MAX_STEPS_PER_MINUTE, row.steps)
        assertEquals(row, WearLinkProtocol.parseStepMinute(WearLinkProtocol.formatStepMinute(row)))
    }

    @Test
    fun `a spread adds to the stored minute it starts in`() {
        val counter = counter(lastAt = minute + 30_000, lastTotal = 100, latest = StepMinute(minute, 90))

        counter.onTotal(minute + 90_000, 160)

        assertEquals(listOf(StepMinute(minute, 120), StepMinute(minute + 60_000, 30)), counter.drain())
    }

    @Test
    fun `a clock set back never replaces a stored minute with a smaller count`() {
        val counter = counter(lastAt = minute + 70_000, lastTotal = 100, latest = StepMinute(minute + 60_000, 90))

        // The wall clock went back across the minute boundary.
        counter.onTotal(minute + 50_000, 103)
        counter.onTotal(minute + 55_000, 105)

        assertEquals(listOf(StepMinute(minute + 60_000, 95)), counter.drain())
    }

    @Test
    fun `a gap of days without movement keeps only the last hour's share, at the gap's pace`() {
        val counter = counter(lastAt = minute, lastTotal = 0)
        val hour = StepMinuteCounter.MAX_SPREAD_MILLIS

        // Two days, 28,800 steps: 10 a minute on average.
        counter.onTotal(minute + 48 * hour, 28_800)
        counter.settle(emptyList())

        val rows = counter.drain()
        assertEquals(60, rows.size)
        assertEquals(minute + 47 * hour, rows.first().epochMillis)
        assertTrue(rows.all { it.steps == 10 })
    }

    @Test
    fun `a gap of hours with movement keeps every step, however long ago they were taken`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        // Five hours, and a ten-minute walk in the first.
        counter.onTotal(at(300), 1_000)
        counter.settle(movement(0, 300, (20 until 30).associateWith { 30 }))

        assertEquals((20 until 30).map { StepMinute(at(it), 100) }, counter.drain())
    }

    @Test
    fun `after a reboot the steps since the boot are counted, spread from the boot`() {
        // On a new boot the recorder starts from total 0 at the boot time.
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(5), 250)
        counter.settle(emptyList())

        val rows = counter.drain()
        assertEquals(250, rows.sumOf { it.steps })
        assertTrue(rows.all { it.steps == 50 })
    }

    @Test
    fun `a short difference while one waits is written at once, and the waiting one adds to its minute`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(5, 30), 120)
        // The watch app opened: the counter reports live.
        counter.onTotal(at(5, 50), 140)
        assertEquals(listOf(StepMinute(at(5), 20)), counter.drain())

        // Minute 4 is whole inside the span, minute 5 only its first 30 s: 2 to 1.
        counter.settle(movement(0, 6, mapOf(4 to 30, 5 to 30)))

        assertEquals(listOf(StepMinute(at(4), 80), StepMinute(at(5), 60)), counter.drain())
    }

    @Test
    fun `a second long difference joins the waiting one`() {
        val counter = counter(lastAt = minute, lastTotal = 0)

        counter.onTotal(at(5), 100)
        counter.onTotal(at(10), 150)

        assertEquals(Pending(minute, at(10), 150), counter.pending)
        assertEquals(emptyList<StepMinute>(), counter.drain())
    }

    @Test
    fun `a waiting difference settles once the sleep minutes reach its reading, or after ten minutes`() {
        val counter = counter(lastAt = minute, lastTotal = 0)
        val reading = at(20, 10)
        counter.onTotal(reading, 300)

        assertFalse(counter.canSettle(movementUpTo = at(19), nowEpochMillis = reading + 60_000))
        assertTrue(counter.canSettle(movementUpTo = at(20), nowEpochMillis = reading + 60_000))
        assertFalse(counter.canSettle(movementUpTo = null, nowEpochMillis = reading + 60_000))
        assertTrue(counter.canSettle(movementUpTo = null, nowEpochMillis = reading + StepMinuteCounter.MAX_WAIT_MILLIS))
        assertFalse(counter(lastTotal = 0).canSettle(movementUpTo = at(30), nowEpochMillis = at(30)))
    }

    @Test
    fun `a waiting difference kept over a restart adds to the stored minutes of its span`() {
        val counter = StepMinuteCounter(
            last = Reading(at(10), 400),
            stored = listOf(StepMinute(minute, 30)),
            pending = Pending(at(0, 30), at(10), 100),
        )

        counter.settle(listOf(moved(0, 30)))

        assertEquals(listOf(StepMinute(minute, 130)), counter.drain())
    }

    @Test
    fun `the stored state reads back, with or without a waiting difference`() {
        val waiting = Stored(boot = 7, last = Reading(at(10), 400), pending = Pending(at(0), at(10), 100))
        val settled = waiting.copy(pending = null)

        assertEquals(waiting, Stored.parse(waiting.format()))
        assertEquals(settled, Stored.parse(settled.format()))
        // What builds before the wait wrote.
        assertEquals(settled, Stored.parse("7,400,${at(10)}"))
        assertEquals(settled, Stored.parse("7,400,${at(10)},${at(0)},${at(10)},0"))
        for (broken in listOf(null, "", "7,400", "7,x,${at(10)}", "7,400,${at(10)},1,2")) assertNull(Stored.parse(broken))
    }
}
