package tech.mmarca.openwatch.core.geo

/**
 * The elevation tiles a connected app (OpenVitals) handed over through OpenLink, as a height
 * per position, so the activity import needs no OpenLink type: the link host keeps the tiles
 * and implements this. OpenWatch imports none itself.
 */
interface SharedElevationTiles {

    /** Whether any tile is held. Read on every import, so from memory. */
    val hasTiles: Boolean

    /** Bilinear elevation in meters, or null when no held tile covers the position. */
    fun elevationAt(latitude: Double, longitude: Double): Double?
}
