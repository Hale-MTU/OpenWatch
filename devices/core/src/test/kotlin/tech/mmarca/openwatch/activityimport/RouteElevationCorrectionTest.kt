package tech.mmarca.openwatch.activityimport

import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import tech.mmarca.healthcalculations.insights.RouteElevation
import tech.mmarca.healthcalculations.model.ExerciseRoutePoint
import tech.mmarca.openwatch.core.geo.SharedElevationTiles

/** DEM altitudes replace the file's only when every point is covered; the gain follows. */
class RouteElevationCorrectionTest {

    private val start = Instant.parse("2026-05-26T08:30:00Z")

    private fun point(index: Int, altitude: Double?) = ExerciseRoutePoint(
        time = start.plusSeconds(index.toLong()),
        latitude = 59.0 + index * 0.001,
        longitude = 24.0 + index * 0.001,
        altitudeMeters = altitude,
        horizontalAccuracyMeters = null,
        verticalAccuracyMeters = null,
    )

    private fun import(points: List<ExerciseRoutePoint>, gain: Double = 999.0) = RouteFileImport(
        fileName = "ACTIVITY_3.fit",
        points = points,
        distanceMeters = 1234.0,
        elevationGainedMeters = gain,
        startTime = start,
        endTime = start.plusSeconds(60),
    )

    /** Tiles as the link host serves them: a height per position, or none held. */
    private class Tiles(
        override val hasTiles: Boolean = true,
        private val height: (Double, Double) -> Double?,
    ) : SharedElevationTiles {
        var lookups = 0
        override fun elevationAt(latitude: Double, longitude: Double): Double? {
            lookups++
            return height(latitude, longitude)
        }
    }

    private fun correct(tiles: SharedElevationTiles, routeImport: RouteFileImport): Pair<RouteFileImport, RouteElevationOutcome> {
        var outcome: RouteElevationOutcome? = null
        val result = RouteElevationCorrector(tiles).correct(routeImport) { outcome = it }
        return result to outcome!!
    }

    @Test fun `every covered point takes the DEM altitude`() {
        val points = listOf(point(0, 10.0), point(1, 12.0), point(2, 10.0))

        val corrected = correctRouteAltitudes(points) { lat, _ -> (lat - 59.0) * 100_000 }!!

        assertEquals(listOf(0.0, 100.0, 200.0), corrected.map { it.altitudeMeters!! }.map { Math.round(it).toDouble() })
        assertEquals(points.map { it.time }, corrected.map { it.time })
    }

    @Test fun `the GPS vertical accuracy goes with the GPS altitude`() {
        // Kept, it would have the elevation filter distrust or drop the DEM altitude.
        val points = listOf(point(0, 10.0).copy(horizontalAccuracyMeters = 30.0, verticalAccuracyMeters = 45.0))

        val corrected = correctRouteAltitudes(points) { _, _ -> 5.0 }!!.single()

        assertNull(corrected.verticalAccuracyMeters)
        assertEquals(30.0, corrected.horizontalAccuracyMeters!!, 0.0)
    }

    @Test fun `one uncovered point drops the whole correction`() {
        val points = listOf(point(0, 10.0), point(1, 12.0), point(2, 10.0))

        assertNull(correctRouteAltitudes(points) { lat, _ -> if (lat > 59.0015) null else 5.0 })
        assertNull(correctRouteAltitudes(emptyList()) { _, _ -> 5.0 })
    }

    @Test fun `the gain is recomputed and everything else is kept`() {
        val original = import(listOf(point(0, 0.0), point(1, 0.0)))
        val corrected = listOf(point(0, 100.0), point(1, 130.0))

        val result = original.withDemElevation(corrected)

        assertEquals(corrected, result.points)
        assertEquals(RouteElevation.routeElevationGain(corrected), result.elevationGainedMeters, 1e-9)
        assertEquals(30.0, result.elevationGainedMeters, 1e-9)
        assertEquals(original.distanceMeters, result.distanceMeters, 1e-9)
        assertEquals(original.startTime, result.startTime)
        assertEquals(original.bleSamples, result.bleSamples)
    }

    @Test fun `the corrector overrides the watch's own ascent when tiles cover the route`() {
        val tiles = Tiles { lat, _ -> (lat - 59.0) * 10_000 }
        val original = import(listOf(point(0, 10.0), point(1, 12.0)), gain = 999.0)

        val (result, outcome) = correct(tiles, original)

        assertEquals(RouteElevationOutcome.CORRECTED, outcome)
        assertEquals(10.0, result.elevationGainedMeters, 1e-6)
        assertEquals(listOf(0.0, 10.0), result.points.map { Math.round(it.altitudeMeters!!).toDouble() })
    }

    @Test fun `the corrector keeps the watch's altitudes when coverage is incomplete`() {
        val original = import(listOf(point(0, 10.0), point(1, 12.0)), gain = 999.0)

        val (result, outcome) = correct(Tiles { _, _ -> null }, original)

        assertSame(original, result)
        assertEquals(RouteElevationOutcome.NOT_COVERED, outcome)
    }

    @Test fun `the corrector keeps the watch's altitudes when a tile cannot be read`() {
        val original = import(listOf(point(0, 10.0), point(1, 12.0)))

        val (result, outcome) = correct(Tiles { _, _ -> throw IOException("the tile is gone") }, original)

        assertSame(original, result)
        assertEquals(RouteElevationOutcome.TILE_UNREADABLE, outcome)
    }

    @Test fun `the corrector does nothing without tiles or without points`() {
        val original = import(listOf(point(0, 10.0), point(1, 12.0)))
        val none = Tiles(hasTiles = false) { _, _ -> 1.0 }

        val (result, outcome) = correct(none, original)

        assertSame(original, result)
        assertEquals(RouteElevationOutcome.NOT_TRIED, outcome)
        assertEquals(0, none.lookups)

        val routeless = import(emptyList())
        assertSame(routeless, correct(Tiles { _, _ -> 1.0 }, routeless).first)
    }
}
