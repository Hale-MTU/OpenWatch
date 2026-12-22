package tech.mmarca.openwatch.devices.huawei

import android.content.Context
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** What OpenBridge gave for a watch's satellite data. */
sealed interface HuaweiBridgeAgnss {
    /** The `HW_AGNSS_RTCM_33` file, made at [madeAtMillis]. */
    class Ready(val file: ByteArray, val madeAtMillis: Long) : HuaweiBridgeAgnss

    /** OpenBridge is not installed, or too old to make it. */
    data object Missing : HuaweiBridgeAgnss

    /** Its "Satellite data for watches" is off. */
    data object Off : HuaweiBridgeAgnss

    /** It could not make a fresh file (no network, or the public data out of date). */
    data object Failed : HuaweiBridgeAgnss
}

/** OpenBridge's satellite data for a watch's GPS, which OpenWatch, without internet, cannot fetch itself. */
interface HuaweiBridgeSatellites {
    fun installed(): Boolean

    /** The assistance file OpenBridge makes from public data; it may download first, so this can take seconds. */
    suspend fun agnss(): HuaweiBridgeAgnss
}

/** [HuaweiBridgeSatellites] over OpenBridge's provider: its release build first, then its debug build. */
@Singleton
class AndroidHuaweiBridgeSatellites @Inject constructor(@param:ApplicationContext private val context: Context) : HuaweiBridgeSatellites {

    override fun installed(): Boolean = AUTHORITIES.any { context.packageManager.resolveContentProvider(it, 0) != null }

    override suspend fun agnss(): HuaweiBridgeAgnss {
        for (authority in AUTHORITIES) {
            if (context.packageManager.resolveContentProvider(authority, 0) == null) continue
            val answer = runCatching { context.contentResolver.call("content://$authority".toUri(), METHOD, null, null) }.getOrNull()
                ?: return HuaweiBridgeAgnss.Failed
            return when (answer.getString(STATUS)) {
                "ready" -> {
                    val file = answer.getByteArray(FILE)
                    val madeAt = answer.getLong(MADE_AT, 0L)
                    if (file == null || file.isEmpty() || madeAt <= 0) HuaweiBridgeAgnss.Failed else HuaweiBridgeAgnss.Ready(file, madeAt)
                }
                "off" -> HuaweiBridgeAgnss.Off
                else -> HuaweiBridgeAgnss.Failed
            }
        }
        return HuaweiBridgeAgnss.Missing
    }

    private companion object {
        val AUTHORITIES = listOf("tech.mmarca.openvitals.bridge.satellites", "tech.mmarca.openvitals.bridge.debug.satellites")
        const val METHOD = "agnss"
        const val STATUS = "status"
        const val FILE = "HW_AGNSS_RTCM_33"
        const val MADE_AT = "made_at"
    }
}
