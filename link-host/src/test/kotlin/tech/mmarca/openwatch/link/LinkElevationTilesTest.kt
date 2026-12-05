package tech.mmarca.openwatch.link

import android.os.ParcelFileDescriptor
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.mmarca.openlink.OpenLink
import tech.mmarca.openlink.OpenLinkElevationTile
import tech.mmarca.openlink.OpenLinkElevationTiles
import tech.mmarca.openlink.OpenLinkTrust
import tech.mmarca.openlink.host.OpenLinkClientRecord
import tech.mmarca.openwatch.core.geo.HgtResolution
import tech.mmarca.openwatch.core.geo.HgtTileLibrary
import tech.mmarca.openwatch.devices.FakeSharedPreferences

/** The tiles a connected app hands over: copied, kept, deleted and dropped with the permission. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkElevationTilesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val prefs = FakeSharedPreferences()
    private val openVitals = OpenLinkClientRecord(
        packageName = OPENVITALS,
        signerSha256 = "ab",
        trust = OpenLinkTrust.TRUSTED,
        capabilities = setOf(OpenLink.CAPABILITY_PROFILE, OpenLink.CAPABILITY_ELEVATION),
    )
    private val clients = MutableStateFlow(listOf(openVitals))
    private val apps = object : InstalledApps {
        val installed = mutableMapOf(OPENVITALS to "OpenVitals", OTHER to "Other")
        override fun labelIfInstalled(packageName: String): String? = installed[packageName]
        override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    }

    /** A descriptor that stands for a file of [bytes] and remembers whether it was closed. */
    private class FakeDescriptor(val bytes: ByteArray, val reportedSize: Long = bytes.size.toLong()) :
        ParcelFileDescriptor(null as ParcelFileDescriptor?) {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    private val directory by lazy { temporaryFolder.newFolder("elevation_tiles") }

    private fun TestScope.tiles() = LinkElevationTiles(
        library = HgtTileLibrary(directory),
        prefs = prefs,
        clients = clients,
        apps = apps,
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        open = { descriptor -> (descriptor as FakeDescriptor).let { ElevationTileFile(it.reportedSize, ByteArrayInputStream(it.bytes)) } },
    ).also { runCurrent() }

    private fun flat(height: Int): ByteArray {
        val buffer = ByteBuffer.allocate(SMALL.toInt()).order(ByteOrder.BIG_ENDIAN)
        repeat(SMALL.toInt() / 2) { buffer.putShort(height.toShort()) }
        return buffer.array()
    }

    private fun tile(longitude: Int, at: Long = AT, descriptor: ParcelFileDescriptor? = null) =
        OpenLinkElevationTile(45, longitude, SMALL, at, descriptor)

    private fun set(vararg tiles: OpenLinkElevationTile) = OpenLinkElevationTiles(tiles.toList())

    @Test
    fun `a tile that comes with its file is copied, held and published, and its file closed`() = runTest {
        val tiles = tiles()
        val published = mutableListOf<OpenLinkElevationTiles>()
        backgroundScope.launch { tiles.changes.collect { published += it } }
        val file = FakeDescriptor(flat(1200))
        assertFalse(tiles.hasTiles)

        tiles.accept(OPENVITALS, set(tile(7, descriptor = file)))
        runCurrent()

        assertTrue(tiles.hasTiles)
        assertEquals(1200.0, tiles.elevationAt(45.5, 7.5)!!, 1e-6)
        assertNull(tiles.elevationAt(45.5, 8.5))
        assertEquals(set(tile(7)), tiles.linkTiles())
        assertEquals(set(tile(7)), published.last())
        assertEquals(SharedElevationStatus(1, "OpenVitals"), tiles.status.value)
        assertTrue(file.closed)
    }

    @Test
    fun `a cell named without a file keeps what is held, and a cell not named is deleted`() = runTest {
        val tiles = tiles()
        tiles.accept(OPENVITALS, set(tile(7, descriptor = FakeDescriptor(flat(100))), tile(8, descriptor = FakeDescriptor(flat(200)))))
        runCurrent()

        tiles.accept(OPENVITALS, set(tile(7), tile(9)))
        runCurrent()

        assertEquals(set(tile(7)), tiles.linkTiles())
        assertEquals(100.0, tiles.elevationAt(45.5, 7.5)!!, 1e-6)
        assertNull(tiles.elevationAt(45.5, 8.5))
    }

    @Test
    fun `a replaced tile takes the new file and its time`() = runTest {
        val tiles = tiles()
        tiles.accept(OPENVITALS, set(tile(7, descriptor = FakeDescriptor(flat(100)))))
        runCurrent()

        tiles.accept(OPENVITALS, set(tile(7, at = AT + 60_000, descriptor = FakeDescriptor(flat(300)))))
        runCurrent()

        assertEquals(set(tile(7, at = AT + 60_000)), tiles.linkTiles())
        assertEquals(300.0, tiles.elevationAt(45.5, 7.5)!!, 1e-6)
    }

    @Test
    fun `what is no file of the size named is not copied, and the answer still goes out`() = runTest {
        val tiles = tiles()
        val published = mutableListOf<OpenLinkElevationTiles>()
        backgroundScope.launch { tiles.changes.collect { published += it } }
        val pipe = FakeDescriptor(flat(100), reportedSize = -1)
        val short = FakeDescriptor(ByteArray(10), reportedSize = SMALL)

        tiles.accept(OPENVITALS, set(tile(7, descriptor = pipe), tile(8, descriptor = short)))
        runCurrent()

        assertFalse(tiles.hasTiles)
        assertEquals(OpenLinkElevationTiles.EMPTY, published.last())
        assertTrue(pipe.closed && short.closed)
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `an app that shares none drops its own tiles, not another app's`() = runTest {
        val tiles = tiles()
        tiles.accept(OPENVITALS, set(tile(7, descriptor = FakeDescriptor(flat(100)))))
        runCurrent()

        tiles.accept(OTHER, OpenLinkElevationTiles.EMPTY)
        runCurrent()
        assertTrue(tiles.hasTiles)

        tiles.accept(OPENVITALS, OpenLinkElevationTiles.EMPTY)
        runCurrent()
        assertFalse(tiles.hasTiles)
        assertEquals(SharedElevationStatus(), tiles.status.value)
    }

    @Test
    fun `the tiles outlive a restart`() = runTest {
        tiles().accept(OPENVITALS, set(tile(7, descriptor = FakeDescriptor(flat(100)))))
        runCurrent()

        val restarted = tiles()

        assertEquals(set(tile(7)), restarted.linkTiles())
        assertEquals(100.0, restarted.elevationAt(45.5, 7.5)!!, 1e-6)
        assertEquals(SharedElevationStatus(1, "OpenVitals"), restarted.status.value)
    }

    @Test
    fun `the copy goes once the app may not share elevation`() = runTest {
        val tiles = tiles()
        tiles.accept(OPENVITALS, set(tile(7, descriptor = FakeDescriptor(flat(100)))))
        runCurrent()

        clients.value = listOf(openVitals.copy(capabilities = setOf(OpenLink.CAPABILITY_PROFILE)))
        runCurrent()

        assertFalse(tiles.hasTiles)
        assertNull(tiles.elevationAt(45.5, 7.5))
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `the copy goes once the app is blocked, forgotten or removed`() = runTest {
        val file = { set(tile(7, descriptor = FakeDescriptor(flat(100)))) }
        val tiles = tiles()

        tiles.accept(OPENVITALS, file())
        runCurrent()
        clients.value = listOf(openVitals.copy(trust = OpenLinkTrust.BLOCKED))
        runCurrent()
        assertFalse(tiles.hasTiles)

        clients.value = listOf(openVitals)
        tiles.accept(OPENVITALS, file())
        runCurrent()
        clients.value = emptyList()
        runCurrent()
        assertFalse(tiles.hasTiles)

        clients.value = listOf(openVitals)
        tiles.accept(OPENVITALS, file())
        runCurrent()
        assertTrue(tiles.hasTiles)
        apps.installed.remove(OPENVITALS)
        apps.changes.tryEmit(Unit)
        runCurrent()
        assertFalse(tiles.hasTiles)
    }

    @Test
    fun `tiles whose app went while OpenWatch was closed are dropped at the start`() = runTest {
        tiles().accept(OPENVITALS, set(tile(7, descriptor = FakeDescriptor(flat(100)))))
        runCurrent()
        clients.value = emptyList()

        val restarted = tiles()

        assertFalse(restarted.hasTiles)
    }

    private companion object {
        const val OPENVITALS = "tech.mmarca.openvitals"
        const val OTHER = "org.example.other"
        const val AT = 1_800_000_000_000L
        val SMALL = HgtResolution.THREE_ARC_SECOND.byteSize
    }
}
