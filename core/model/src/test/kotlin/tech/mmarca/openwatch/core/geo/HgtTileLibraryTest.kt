package tech.mmarca.openwatch.core.geo

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Copy, replace, delete and lookup over a directory of tiles. */
class HgtTileLibraryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val key = HgtTileKey(45, 7)
    private val small = HgtResolution.THREE_ARC_SECOND.byteSize
    private val at = 1_800_000_000_000L
    private lateinit var directory: File
    private lateinit var library: HgtTileLibrary

    @Before
    fun setUp() {
        directory = temporaryFolder.newFolder("elevation_tiles")
        library = HgtTileLibrary(directory)
    }

    @Test fun `a tile is stored under its cell's name with the time it came with`() {
        val tile = library.importTile(key, flatTile(100).stream(), small, at)

        assertEquals(ElevationTile(key, HgtResolution.THREE_ARC_SECOND, small, at), tile)
        assertTrue(File(directory, "N45E007.hgt").isFile)
        assertEquals(listOf(tile), library.scan())
        assertEquals(100.0, library.elevationAt(45.5, 7.5)!!, 1e-6)
    }

    @Test fun `a size that is no grid's is refused before anything is copied`() {
        val failure = runCatching { library.importTile(key, ByteArray(1000).stream(), 1000, at) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(emptyList<File>(), directory.listFiles().orEmpty().toList())
    }

    @Test fun `a stream shorter or longer than the tile was said to be leaves nothing behind`() {
        val short = runCatching { library.importTile(key, ByteArray(1000).stream(), small, at) }.exceptionOrNull()
        val long = runCatching { library.importTile(key, ByteArray(small.toInt() + 1).stream(), small, at) }.exceptionOrNull()

        assertTrue(short is IllegalArgumentException)
        assertTrue(long is IllegalArgumentException)
        assertEquals(emptyList<File>(), directory.listFiles().orEmpty().toList())
    }

    @Test fun `copying a cell again replaces the file and the cached mapping`() {
        library.importTile(key, flatTile(100).stream(), small, at)
        assertEquals(100.0, library.elevationAt(45.5, 7.5)!!, 1e-6)

        library.importTile(key, flatTile(300).stream(), small, at + 60_000)

        assertEquals(300.0, library.elevationAt(45.5, 7.5)!!, 1e-6)
        assertEquals(listOf(at + 60_000), library.scan().map { it.modifiedAtMillis })
    }

    @Test fun `scan ignores stray files and lists the tiles by cell`() {
        File(directory, "notes.txt").writeText("x")
        File(directory, "N45E007.hgt.tmp").writeBytes(flatTile(1))
        File(directory, "N45E009.hgt").writeBytes(ByteArray(10))
        File(directory, "N45E008.hgt").writeBytes(flatTile(1))
        File(directory, "N45E007.hgt").writeBytes(flatTile(1))

        assertEquals(listOf(key, HgtTileKey(45, 8)), library.scan().map { it.key })
    }

    @Test fun `delete removes the file and forgets the mapping`() {
        library.importTile(key, flatTile(100).stream(), small, at)

        assertTrue(library.deleteTile(key))

        assertFalse(File(directory, "N45E007.hgt").exists())
        assertEquals(emptyList<ElevationTile>(), library.scan())
        assertNull(library.elevationAt(45.5, 7.5))
    }

    @Test fun `clear removes every tile and what a broken copy left`() {
        library.importTile(key, flatTile(100).stream(), small, at)
        library.importTile(HgtTileKey(45, 8), flatTile(200).stream(), small, at)
        assertEquals(100.0, library.elevationAt(45.5, 7.5)!!, 1e-6)
        File(directory, "N45E009.hgt.tmp").writeBytes(ByteArray(10))

        library.clear()

        assertEquals(emptyList<File>(), directory.listFiles().orEmpty().toList())
        assertNull(library.elevationAt(45.5, 7.5))
    }

    @Test fun `positions without a tile are null`() {
        library.importTile(key, flatTile(100).stream(), small, at)

        assertNull(library.elevationAt(46.5, 7.5))
    }

    @Test fun `a one-tile cache still serves two tiles correctly`() {
        val one = HgtTileLibrary(directory, maxOpenTiles = 1)
        one.importTile(key, flatTile(100).stream(), small, at)
        one.importTile(HgtTileKey(45, 8), flatTile(200).stream(), small, at)

        assertEquals(100.0, one.elevationAt(45.5, 7.5)!!, 1e-6)
        assertEquals(200.0, one.elevationAt(45.5, 8.5)!!, 1e-6)
        assertEquals(100.0, one.elevationAt(45.5, 7.5)!!, 1e-6)
    }

    private fun flatTile(value: Int, resolution: HgtResolution = HgtResolution.THREE_ARC_SECOND): ByteArray {
        val n = resolution.samplesPerSide
        val buffer = ByteBuffer.allocate(resolution.byteSize.toInt()).order(ByteOrder.BIG_ENDIAN)
        repeat(n * n) { buffer.putShort(value.toShort()) }
        return buffer.array()
    }

    private fun ByteArray.stream() = ByteArrayInputStream(this)
}
