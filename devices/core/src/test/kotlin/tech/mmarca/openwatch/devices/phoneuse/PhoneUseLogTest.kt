package tech.mmarca.openwatch.devices.phoneuse

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.healthcalculations.insights.PhoneUse
import tech.mmarca.openwatch.devices.FakeSharedPreferences

class PhoneUseLogTest {

    private val prefs = FakeSharedPreferences()
    private var estimates = true
    private var now = at("2026-12-27T00:00:00Z")
    private val log = log()

    private fun log() = PhoneUseLog(prefs, { estimates }, { now }, { ZoneOffset.UTC })

    private fun at(time: String): Instant = Instant.parse(time)

    private fun used(from: String, to: String, by: PhoneUseLog = log) {
        now = at(from)
        by.unlocked()
        now = at(to)
        by.wentDark()
    }

    private fun all() = log.between(Instant.EPOCH, at("2100-01-01T00:00:00Z"))

    @Test
    fun `a use is from the unlock to the dark screen, and outlives the process`() {
        used("2026-12-27T03:00:05Z", "2026-12-27T03:04:10Z")
        val use = PhoneUse.Use(at("2026-12-27T03:00:05Z"), at("2026-12-27T03:04:10Z"))
        assertEquals(listOf(use), all())
        assertEquals(listOf(use), log().between(at("2026-12-27T03:04:00Z"), at("2026-12-27T08:00:00Z")))
        assertTrue(log().between(at("2026-12-27T03:05:00Z"), at("2026-12-27T08:00:00Z")).isEmpty())
    }

    @Test
    fun `a screen that goes dark without an unlock is no use`() {
        log.wentDark()
        assertTrue(all().isEmpty())
        assertFalse(prefs.contains("uses"))
    }

    @Test
    fun `a use still going on counts up to now`() {
        now = at("2026-12-27T07:00:00Z")
        log.unlocked()
        now = at("2026-12-27T07:10:00Z")
        assertEquals(listOf(PhoneUse.Use(at("2026-12-27T07:00:00Z"), now)), all())
    }

    @Test
    fun `the afternoon is not kept, and neither is what is two days old`() {
        used("2026-12-27T03:00:00Z", "2026-12-27T03:01:00Z")
        used("2026-12-27T15:00:00Z", "2026-12-27T15:30:00Z")
        assertEquals(1, all().size)
        used("2026-12-29T04:00:00Z", "2026-12-29T04:01:00Z")
        assertEquals(listOf(at("2026-12-29T04:00:00Z")), all().map { it.from })
    }

    @Test
    fun `without a device whose nights are estimated nothing is kept, and what was goes`() {
        used("2026-12-27T03:00:00Z", "2026-12-27T03:01:00Z")
        estimates = false
        used("2026-12-27T04:00:00Z", "2026-12-27T04:01:00Z")
        assertTrue(all().isEmpty())
        assertFalse(prefs.contains("uses"))
    }
}
