package tech.mmarca.openwatch.core.geo

import java.io.File
import java.io.IOException
import java.io.InputStream

/** One SRTM tile held on disk. The file name is the key and the size is the resolution. */
data class ElevationTile(
    val key: HgtTileKey,
    val resolution: HgtResolution,
    val sizeBytes: Long,
    /** When the app that handed the tile over got it: the file's own time, which a replaced tile changes. */
    val modifiedAtMillis: Long,
)

/**
 * The SRTM tiles stored in one directory, plus a small cache of open
 * mappings. Pure JVM: the link host adds Android on top.
 *
 * As in OpenVitals there is no metadata file. The name is the key, the size
 * is the resolution and the modification time is the one the tile came with,
 * so a directory scan is the whole truth and a half-written `.tmp` is simply
 * not listed. OpenWatch imports no tile itself: each is copied from a stream
 * a connected app handed over, so there is no zip and no file name to parse.
 */
class HgtTileLibrary(
    private val directory: File,
    private val maxOpenTiles: Int = DefaultMaxOpenTiles,
) {
    private val lock = Any()
    private val open = object : LinkedHashMap<HgtTileKey, HgtTile>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<HgtTileKey, HgtTile>): Boolean =
            size > maxOpenTiles
    }

    /** The last tile hit, so a route of thousands of points does one lookup per tile crossing. */
    @Volatile
    private var last: HgtTile? = null

    /** Every valid tile in the directory, by cell. */
    fun scan(): List<ElevationTile> =
        directory.listFiles()
            .orEmpty()
            .mapNotNull { file -> file.toElevationTile() }
            .sortedWith(compareBy({ it.key.latitude }, { it.key.longitude }))

    fun fileFor(key: HgtTileKey): File = File(directory, key.fileName)

    /** Bilinear elevation in meters, or null when no held tile covers the position. */
    fun elevationAt(latitude: Double, longitude: Double): Double? {
        val key = HgtTileKey.forPosition(latitude, longitude)
        val tile = last?.takeIf { it.key == key } ?: tileFor(key) ?: return null
        last = tile
        return tile.elevationAt(latitude, longitude)
    }

    /** The open tile for a cell, or null when its file is absent or malformed. */
    fun tileFor(key: HgtTileKey): HgtTile? = synchronized(lock) {
        open[key]?.let { return it }
        val file = fileFor(key)
        if (!file.isFile) return null
        val tile = runCatching { HgtTile.open(key, file) }.getOrNull() ?: return null
        open[key] = tile
        tile
    }

    /** Drops a cached mapping so a replaced or deleted file is not read through the old buffer. */
    fun evict(key: HgtTileKey) {
        synchronized(lock) {
            open.remove(key)
            if (last?.key == key) last = null
        }
    }

    /**
     * Copies the tile of cell [key] into the directory: exactly [sizeBytes] from [input], which
     * must be one of the two grids' sizes, kept with the time [modifiedAtMillis]. Replaces a
     * tile of the same cell. A stream that is shorter or longer leaves nothing behind.
     */
    @Throws(IOException::class)
    fun importTile(key: HgtTileKey, input: InputStream, sizeBytes: Long, modifiedAtMillis: Long): ElevationTile {
        require(HgtResolution.forByteSize(sizeBytes) != null) { "This is not a 1 or 3 arc-second SRTM .hgt tile." }
        directory.mkdirs()
        val finalFile = fileFor(key)
        val tempFile = File(directory, "${key.fileName}.tmp")
        try {
            tempFile.delete()
            val copied = copyBounded(input, tempFile, limit = sizeBytes)
            require(copied == sizeBytes) { "The tile is shorter than it was said to be." }
            // The time the tile came with says which file this is; a copy stamped now would look replaced.
            tempFile.setLastModified(modifiedAtMillis)
            evict(key)
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                finalFile.setLastModified(modifiedAtMillis)
                tempFile.delete()
            }
        } catch (error: Throwable) {
            tempFile.delete()
            throw error
        }
        return finalFile.toElevationTile()
            ?: throw IOException("The tile could not be read back after the copy.")
    }

    fun deleteTile(key: HgtTileKey): Boolean {
        evict(key)
        return fileFor(key).delete()
    }

    /** Deletes every tile and every half-written copy. */
    fun clear() {
        directory.listFiles().orEmpty().forEach { file ->
            HgtTileKey.parse(file.name)?.let(::evict)
            file.delete()
        }
    }

    private fun File.toElevationTile(): ElevationTile? {
        if (!isFile) return null
        val key = HgtTileKey.parse(name) ?: return null
        if (name != key.fileName) return null
        val resolution = HgtResolution.forByteSize(length()) ?: return null
        return ElevationTile(
            key = key,
            resolution = resolution,
            sizeBytes = length(),
            modifiedAtMillis = lastModified(),
        )
    }

    private fun copyBounded(input: InputStream, destination: File, limit: Long): Long {
        var total = 0L
        destination.outputStream().use { output ->
            val buffer = ByteArray(CopyBufferSize)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= limit) { "The tile is longer than it was said to be." }
                output.write(buffer, 0, read)
            }
        }
        return total
    }

    private companion object {
        const val DefaultMaxOpenTiles = 4
        const val CopyBufferSize = 128 * 1024
    }
}
