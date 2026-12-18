package tech.mmarca.openwatch.devices.huawei

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** Something that answers what a band sends of its own accord on a held link: its finding the phone, its music buttons, its weather request. */
interface HuaweiBandListener {
    /** Whether [packet] is this listener's to handle. */
    fun handles(packet: HuaweiPacket): Boolean

    suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket)

    /** Runs while [link] is held, and is cancelled when it drops: what the phone sends the band of its own accord, such as the weather. */
    suspend fun whileHeld(device: BleSensorDevice, link: HuaweiLink) {}
}

/**
 * Answers what a band sends of its own accord while a link is held open to it, until the link
 * drops: its battery as it changes, its questions about the phone (answered as the vendor's app
 * would, without anything of the phone's own), and whatever a [HuaweiBandListener] takes.
 */
@Singleton
class HuaweiBandResponder @Inject constructor(
    private val registry: DeviceRegistry,
    private val store: HuaweiStore,
    private val listeners: Set<@JvmSuppressWildcards HuaweiBandListener>,
) {
    private val log = DeviceLog("Huawei")

    suspend fun serve(device: BleSensorDevice, link: HuaweiLink) {
        coroutineScope {
            val answering = launch {
                link.unsolicited.collect { packet ->
                    try {
                        handle(device, link, packet)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // One answer that fails is no reason to give up the link.
                        log.log("unasked ${"%02x/%02x".format(packet.serviceId, packet.commandId)} not answered: ${error::class.simpleName}")
                    }
                }
            }
            val sending = listeners.map { listener ->
                launch {
                    try {
                        listener.whileHeld(device, link)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        log.log("${listener::class.simpleName} stopped: ${error::class.simpleName}")
                    }
                }
            }
            link.awaitLost()
            answering.cancel()
            sending.forEach { it.cancel() }
        }
    }

    internal suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) {
        when {
            packet.isOf(HuaweiDeviceConfig.SERVICE, HuaweiDeviceConfig.BATTERY_CHANGED) -> {
                val battery = HuaweiDeviceConfig.battery(packet.tlv())
                battery.percent?.let { registry.updateBatteryLevel(device.id, it) }
                if (battery.charging != null) store.putCharging(device.id, battery.charging)
            }
            packet.isOf(HuaweiPhoneAnswers.SERVICE, HuaweiPhoneAnswers.PHONE_INFO) -> {
                val asked = packet.tlv()
                if (!HuaweiPhoneAnswers.isAcknowledgement(asked)) {
                    link.send(HuaweiPhoneAnswers.SERVICE, HuaweiPhoneAnswers.PHONE_INFO, HuaweiPhoneAnswers.phoneInfo(asked))
                }
            }
            packet.isOf(HuaweiPhoneAnswers.SERVICE, HuaweiPhoneAnswers.PERMISSION_CHECK) ->
                link.send(HuaweiPhoneAnswers.SERVICE, HuaweiPhoneAnswers.PERMISSION_CHECK, HuaweiPhoneAnswers.permission(packet.tlv()))
            else -> listeners.firstOrNull { it.handles(packet) }?.handle(device, link, packet)
        }
    }
}
