package tech.mmarca.openwatch.devices.huawei

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The links held open to bands, by device id: [HuaweiLinkHub] puts them here, and a sync or a
 * screen that would dial a band uses the held one instead, as a band takes one link at a time.
 */
@Singleton
class HuaweiHeldLinks @Inject constructor() {
    private val links = ConcurrentHashMap<String, HuaweiLink>()
    private val _connected = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** Whether each band with a held link has it up, by device id. */
    val connected: StateFlow<Map<String, Boolean>> = _connected.asStateFlow()

    fun linkFor(deviceId: String): HuaweiLink? = links[deviceId]?.takeIf { it.isSealed }

    fun put(deviceId: String, link: HuaweiLink) {
        links[deviceId] = link
        publish()
    }

    fun remove(deviceId: String, link: HuaweiLink) {
        links.remove(deviceId, link)
        publish()
    }

    private fun publish() {
        _connected.value = links.mapValues { true }
    }
}
