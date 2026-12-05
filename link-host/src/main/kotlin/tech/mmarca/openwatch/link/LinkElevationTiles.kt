package tech.mmarca.openwatch.link

import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tech.mmarca.openlink.OpenLink
import tech.mmarca.openlink.OpenLinkElevationTile
import tech.mmarca.openlink.OpenLinkElevationTiles
import tech.mmarca.openlink.OpenLinkTrust
import tech.mmarca.openlink.host.OpenLinkClientRecord
import tech.mmarca.openlink.host.OpenLinkHostCore
import tech.mmarca.openwatch.core.geo.ElevationTile
import tech.mmarca.openwatch.core.geo.HgtTileKey
import tech.mmarca.openwatch.core.geo.HgtTileLibrary
import tech.mmarca.openwatch.core.geo.SharedElevationTiles
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.devices.core.DeviceLog

/** What Settings says of the tiles: how many are held, and the app that handed them over. */
data class SharedElevationStatus(val tileCount: Int = 0, val fromApp: String? = null)

/** A handed-over tile's file: its size as the system reports it (-1 for what is no file) and its bytes. */
class ElevationTileFile(val sizeBytes: Long, val bytes: InputStream)

/**
 * The elevation tiles a connected app hands over through OpenLink (version 4, capability
 * `elevation`): OpenVitals' tiles, which the activity import corrects a watch's altitudes with
 * ([SharedElevationTiles]). OpenWatch imports none itself and has no switch: OpenVitals shares
 * its tiles while its own correction is on, and an empty set when it is off.
 *
 * A copy is kept in the app's files, since a watch syncs with OpenVitals closed. It is one set,
 * the last app's, and it is deleted once that app is removed, forgotten, blocked or has the
 * capability taken back, so the copy never outlives the permission it came under.
 *
 * The link answers on a binder thread, so [linkTiles] and the lookups read from memory; the
 * copying runs on the io dispatcher, one call after another. [changes] says what to publish:
 * the tiles held after every call, which is the caller's answer.
 */
@Singleton
class LinkElevationTiles(
    private val library: HgtTileLibrary,
    private val prefs: SharedPreferences,
    private val clients: StateFlow<List<OpenLinkClientRecord>>,
    private val apps: InstalledApps,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val open: (ParcelFileDescriptor) -> ElevationTileFile = { ElevationTileFile(it.statSize, ParcelFileDescriptor.AutoCloseInputStream(it)) },
) : SharedElevationTiles {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        host: OpenLinkHostCore,
        apps: InstalledApps,
        @ApplicationScope scope: CoroutineScope,
        dispatchers: DispatcherProvider,
    ) : this(
        library = HgtTileLibrary(File(context.filesDir, TILES_DIRECTORY)),
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
        clients = host.clients,
        apps = apps,
        scope = scope,
        io = dispatchers.io,
    )

    private val log = DeviceLog("LinkElevation")
    private val disk = Mutex()
    private val held = MutableStateFlow(library.scan())
    private val owner = MutableStateFlow(prefs.getString(KEY_OWNER, null))
    private val _status = MutableStateFlow(status())

    // The last one is replayed: a client may hand tiles over before the app's start has begun
    // collecting, and the publish is its only answer.
    private val _changes = MutableSharedFlow<OpenLinkElevationTiles>(replay = 1, extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The tiles held after every call and every change, for the link to publish. */
    val changes: SharedFlow<OpenLinkElevationTiles> = _changes.asSharedFlow()

    /** How many tiles are held and whose they are, for Settings. */
    val status: StateFlow<SharedElevationStatus> = _status.asStateFlow()

    init {
        // The copy goes with the permission: looked at when the app starts, and whenever a
        // client's record or the installed apps change.
        scope.launch(io) {
            combine(clients, apps.changes.onStart { emit(Unit) }) { _, _ -> }.collect {
                disk.withLock {
                    if (held.value.isNotEmpty() && !ownerMayShare()) {
                        library.clear()
                        setOwner(null)
                        refresh()
                        log.log("dropped the tiles: the app that shared them no longer may")
                        _changes.tryEmit(linkTiles())
                    }
                }
            }
        }
    }

    override val hasTiles: Boolean get() = held.value.isNotEmpty()

    override fun elevationAt(latitude: Double, longitude: Double): Double? = library.elevationAt(latitude, longitude)

    /** What OpenLink's `elevationTiles()` answers. */
    fun linkTiles(): OpenLinkElevationTiles = OpenLinkElevationTiles(held.value.map { it.toLink() })

    /**
     * Takes what [packageName] sent, already checked by the library: copies the tiles that came
     * with a file, keeps what is held of the other cells it names, deletes the cells it does
     * not name, and publishes what is then held, also when nothing changed. Returns at once;
     * the descriptors are closed when the copying is done.
     */
    fun accept(packageName: String, tiles: OpenLinkElevationTiles) {
        scope.launch(io) {
            try {
                disk.withLock { take(packageName, tiles) }
            } finally {
                tiles.closeDescriptors()
                _changes.tryEmit(linkTiles())
            }
        }
    }

    private fun take(packageName: String, tiles: OpenLinkElevationTiles) {
        val named = tiles.tiles
        if (named.isEmpty()) {
            // An app that holds no tiles does not take away the ones another app handed over.
            val by = owner.value
            if (by != null && by != packageName) return
            library.clear()
            setOwner(null)
            refresh()
            return
        }
        setOwner(packageName)
        val files = named.filter { it.descriptor != null }
        val copied = files.count(::copy)
        val cells = named.mapTo(HashSet()) { HgtTileKey(it.latitude, it.longitude) }
        val gone = library.scan().filter { it.key !in cells }.onEach { library.deleteTile(it.key) }
        refresh()
        log.log("took ${named.size} tiles: copied $copied of ${files.size} files, deleted ${gone.size}, hold ${held.value.size}")
    }

    /** Copies one tile's file. False when it is no file of the size named, or the copy failed (no room). */
    private fun copy(tile: OpenLinkElevationTile): Boolean = runCatching {
        val file = open(tile.descriptor ?: return false)
        file.bytes.use { bytes ->
            // A pipe has no size and may never end; only a file of the size named is read.
            require(file.sizeBytes == tile.sizeBytes) { "The descriptor is not a file of the size named." }
            library.importTile(HgtTileKey(tile.latitude, tile.longitude), bytes, tile.sizeBytes, tile.modifiedAtMillis)
        }
    }.isSuccess

    /** Whether the app that handed the tiles over is still installed, trusted and allowed `elevation`. */
    private fun ownerMayShare(): Boolean {
        val packageName = owner.value ?: return false
        val record = clients.value.firstOrNull { it.packageName == packageName } ?: return false
        if (record.trust != OpenLinkTrust.TRUSTED || OpenLink.CAPABILITY_ELEVATION !in record.capabilities) return false
        return apps.labelIfInstalled(packageName) != null
    }

    private fun setOwner(packageName: String?) {
        if (owner.value == packageName) return
        prefs.edit { if (packageName == null) remove(KEY_OWNER) else putString(KEY_OWNER, packageName) }
        owner.value = packageName
    }

    private fun refresh() {
        held.value = library.scan()
        _status.value = status()
    }

    private fun status(): SharedElevationStatus =
        SharedElevationStatus(held.value.size, owner.value?.let(apps::labelIfInstalled))

    private fun ElevationTile.toLink() = OpenLinkElevationTile(key.latitude, key.longitude, sizeBytes, modifiedAtMillis)

    private companion object {
        const val TILES_DIRECTORY = "elevation_tiles"
        const val PREFS = "openlink_elevation"
        const val KEY_OWNER = "handed_over_by"
    }
}
