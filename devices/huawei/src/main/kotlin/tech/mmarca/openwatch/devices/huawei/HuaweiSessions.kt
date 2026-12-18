package tech.mmarca.openwatch.devices.huawei

import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** A band that has no key kept, or that refused the one kept: it must be added again. */
class HuaweiNotPairedException(cause: Throwable? = null) : HuaweiProtocolException("the band must be paired again", cause)

/**
 * Opens sessions with a band: the link, the handshake with what the phone keeps for it, and
 * the body run on the sealed link. Each message's direction, command and size go to the debug
 * log, never a value.
 */
@Singleton
class HuaweiSessions @Inject constructor(
    private val radio: HuaweiRadio,
    private val store: HuaweiStore,
) {
    private val log = DeviceLog("Huawei")

    /** A session with a registered band, under the key its pairing left. A band that refuses the key is marked so. */
    suspend fun <T> open(device: BleSensorDevice, owner: String, body: suspend (HuaweiLink) -> T): T {
        val identity = store.identity(device.id)
        val key = store.key(device.id)
        if (identity == null || key == null) throw HuaweiNotPairedException()
        return radio.withTransport(device.address, store.isClassic(device.id), owner) { transport ->
            transport.withHuaweiLink(log::log) { link ->
                try {
                    HuaweiHandshake(link, identity, device.address, storedKey = key, mayPair = false).run()
                } catch (lost: HuaweiPairingLostException) {
                    log.log("the band refused the kept key")
                    store.putRefused(device.id, true)
                    throw HuaweiNotPairedException(lost)
                }
                if (store.isRefused(device.id)) store.putRefused(device.id, false)
                body(link)
            }
        }
    }

    /** Pairs with the band at [address] as [identity], and runs [body] on the session it opens. */
    suspend fun <T> pair(
        address: String,
        classic: Boolean,
        identity: HuaweiIdentity,
        owner: String,
        onStep: (HuaweiHandshakeStep) -> Unit,
        body: suspend (HuaweiLink, HuaweiSessionStart) -> T,
    ): T = radio.withTransport(address, classic, owner) { transport ->
        transport.withHuaweiLink(log::log) { link ->
            val start = HuaweiHandshake(link, identity, address, storedKey = null, mayPair = true, onStep = onStep).run()
            log.log("paired by handshake ${start.params.deviceSupportType}")
            body(link, start)
        }
    }
}
