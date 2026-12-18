package tech.mmarca.openwatch.devices.huawei

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import tech.mmarca.openwatch.devices.core.findphone.FindPhoneRinger
import tech.mmarca.openwatch.devices.media.PhoneMediaCommand
import tech.mmarca.openwatch.devices.media.PhoneMediaSource
import tech.mmarca.openwatch.devices.media.PhoneMediaState
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The band's own screens that act on the phone: its music screen, told what plays when it opens
 * and after each button (play, pause, the previous and next track, the volume), the button
 * carried out by the phone's media session; and its finding the phone, which rings it.
 */
@Singleton
class HuaweiPhoneControlsListener @Inject constructor(
    private val media: PhoneMediaSource,
    private val ringer: FindPhoneRinger,
) : HuaweiBandListener {

    override fun handles(packet: HuaweiPacket): Boolean =
        packet.isOf(HuaweiPhoneControls.MUSIC, HuaweiPhoneControls.MUSIC_OPENED) ||
            packet.isOf(HuaweiPhoneControls.MUSIC, HuaweiPhoneControls.MUSIC_BUTTON) ||
            packet.isOf(HuaweiPhoneControls.FIND_PHONE, HuaweiPhoneControls.FIND_PHONE_ASKED)

    override suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) {
        if (packet.serviceId == HuaweiPhoneControls.FIND_PHONE) {
            if (HuaweiPhoneControls.findPhone(packet.tlv())) ringer.start(RING_SECONDS) else ringer.stop()
            return
        }
        when (packet.commandId) {
            HuaweiPhoneControls.MUSIC_OPENED -> {
                link.send(HuaweiPhoneControls.MUSIC, HuaweiPhoneControls.MUSIC_OPENED, HuaweiPhoneControls.ok())
                sendInfo(link)
            }
            HuaweiPhoneControls.MUSIC_BUTTON -> {
                // The music screen left, or a button this does not know: not answered, as the
                // band then answers the answer.
                val command = when (HuaweiPhoneControls.button(packet.tlv())) {
                    HuaweiMusicButton.PLAY -> PhoneMediaCommand.PLAY
                    HuaweiMusicButton.PAUSE -> PhoneMediaCommand.PAUSE
                    HuaweiMusicButton.PREVIOUS -> PhoneMediaCommand.PREVIOUS
                    HuaweiMusicButton.NEXT -> PhoneMediaCommand.NEXT
                    HuaweiMusicButton.VOLUME_UP -> PhoneMediaCommand.VOLUME_UP
                    HuaweiMusicButton.VOLUME_DOWN -> PhoneMediaCommand.VOLUME_DOWN
                    HuaweiMusicButton.LEFT_SCREEN, null -> return
                }
                link.send(HuaweiPhoneControls.MUSIC, HuaweiPhoneControls.MUSIC_BUTTON, HuaweiPhoneControls.ok())
                media.perform(command)
                // The player takes a moment to say what it does now.
                delay(SETTLE_MILLIS)
                sendInfo(link)
            }
        }
    }

    private suspend fun sendInfo(link: HuaweiLink) {
        val state: PhoneMediaState? = if (media.hasAccess()) media.current() else null
        link.send(
            HuaweiPhoneControls.MUSIC,
            HuaweiPhoneControls.MUSIC_INFO,
            HuaweiPhoneControls.info(
                HuaweiMusicState(
                    artist = state?.artist,
                    title = state?.title,
                    playing = state?.playing == true,
                    maxVolume = VOLUME_STEPS,
                    volume = ((state?.volume ?: 0f) * VOLUME_STEPS).toInt().coerceIn(0, VOLUME_STEPS),
                ),
            ),
        )
    }

    private companion object {
        const val RING_SECONDS = 60
        const val SETTLE_MILLIS = 150L
        const val VOLUME_STEPS = 15
    }
}
