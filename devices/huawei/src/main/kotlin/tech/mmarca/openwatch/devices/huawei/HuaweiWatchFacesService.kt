package tech.mmarca.openwatch.devices.huawei

import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** A band's faces and its screen, as the watch faces screen shows them. */
data class HuaweiWatchFaceShelf(val faces: List<HuaweiWatchFace>, val screen: HuaweiScreen)

/** How installing a face file ended. */
enum class HuaweiFaceInstall { INSTALLED, NOT_A_FACE, WRONG_SCREEN, REFUSED }

/** What the watch faces screen does to a band's faces. */
interface HuaweiWatchFaceActions {
    suspend fun shelf(deviceId: String): HuaweiWatchFaceShelf

    suspend fun activate(deviceId: String, face: HuaweiWatchFace)

    suspend fun delete(deviceId: String, face: HuaweiWatchFace)

    /** Installs the face file [bytes], checked first against the band's screen; [onProgress] hears the percent sent. */
    suspend fun install(deviceId: String, bytes: ByteArray, onProgress: (Int) -> Unit): HuaweiFaceInstall
}

/** Lists, switches, deletes and installs a band's watch faces over its held link, or a link of its own. */
@Singleton
class HuaweiWatchFacesService @Inject constructor(
    private val registry: DeviceRegistry,
    private val sessions: HuaweiSessions,
    private val store: HuaweiStore,
) : HuaweiWatchFaceActions {
    /** Whether the band said, at its last session, that it has watch faces to manage. */
    fun available(deviceId: String): Boolean =
        store.capabilities(deviceId).supports(HuaweiWatchFaces.SERVICE, HuaweiWatchFaces.PARAMS)

    override suspend fun shelf(deviceId: String): HuaweiWatchFaceShelf = withFaces(deviceId) { HuaweiWatchFaceShelf(it.list(), it.screen()) }

    override suspend fun activate(deviceId: String, face: HuaweiWatchFace) = withFaces(deviceId) { it.activate(face) }

    override suspend fun delete(deviceId: String, face: HuaweiWatchFace) = withFaces(deviceId) { it.delete(face) }

    override suspend fun install(deviceId: String, bytes: ByteArray, onProgress: (Int) -> Unit): HuaweiFaceInstall {
        val face = HuaweiWatchFacePackage.read(bytes) ?: return HuaweiFaceInstall.NOT_A_FACE
        return withFaces(deviceId) { faces ->
            when {
                !face.fits(faces.screen()) -> HuaweiFaceInstall.WRONG_SCREEN
                else -> try {
                    faces.install(face, onProgress)
                    HuaweiFaceInstall.INSTALLED
                } catch (_: HuaweiUploadRefusedException) {
                    HuaweiFaceInstall.REFUSED
                }
            }
        }
    }

    private suspend fun <T> withFaces(deviceId: String, body: suspend (HuaweiWatchFaces) -> T): T {
        val device: BleSensorDevice = registry.devices.firstOrNull { it.id == deviceId } ?: throw HuaweiNotPairedException()
        return sessions.open(device, RadioLeaseOwner.SETTINGS) { link -> body(HuaweiWatchFaces(link, store.capabilities(deviceId))) }
    }
}
