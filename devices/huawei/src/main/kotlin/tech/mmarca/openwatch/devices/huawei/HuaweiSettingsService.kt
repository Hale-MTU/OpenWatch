package tech.mmarca.openwatch.devices.huawei

import android.content.Context
import android.text.format.DateFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import tech.mmarca.healthcalculations.preferences.BiologicalSex
import tech.mmarca.openwatch.data.repository.contract.BodyProfileRepository
import tech.mmarca.openwatch.data.repository.contract.HuaweiPhonePreferences
import tech.mmarca.openwatch.devices.core.DailyGoal
import tech.mmarca.openwatch.devices.core.SharedGoals
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** How the phone writes dates and times, and its language: what the band is told to follow. */
data class HuaweiPhoneFormats(val languageTag: String, val hours24: Boolean, val dateOrder: HuaweiDateOrder)

/**
 * A band's settings. What follows the app (the wearer's body from the body profile, the step
 * goal the connected apps share, the units, and the phone's language and date and time formats)
 * is sent on every held link. The wearer's choices for the band ([HuaweiChoices]) are sent when
 * chosen, and once after pairing; the band's stress measuring among them, from the calibration
 * kept for it ([HuaweiStressCalibrator]).
 */
@Singleton
class HuaweiSettingsService internal constructor(
    private val store: HuaweiStore,
    private val held: HuaweiHeldLinks,
    private val bodyProfile: BodyProfileRepository,
    private val goals: SharedGoals,
    private val preferences: HuaweiPhonePreferences,
    private val formats: () -> HuaweiPhoneFormats,
    private val today: () -> LocalDate,
) : HuaweiBandListener {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        store: HuaweiStore,
        held: HuaweiHeldLinks,
        bodyProfile: BodyProfileRepository,
        goals: SharedGoals,
        preferences: HuaweiPhonePreferences,
    ) : this(store, held, bodyProfile, goals, preferences, { phoneFormats(context) }, LocalDate::now)

    private val log = HuaweiLog

    override fun handles(packet: HuaweiPacket): Boolean = false

    override suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) = Unit

    override suspend fun whileHeld(device: BleSensorDevice, link: HuaweiLink) {
        val capabilities = store.capabilities(device.id)
        send(link, capabilities, followed(capabilities), "profile, goal and formats")
        if (!store.choicesSent(device.id)) {
            val choices = store.choices(device.id)
            send(link, capabilities, choices.settings(), "choices not sent before")
            sendStress(link, capabilities, device.id, choices.autoStress)
            store.putChoicesSent(device.id, true)
        }
    }

    /** Whether the band measures stress on its own once the phone has calibrated it. */
    fun takesStress(deviceId: String): Boolean = HuaweiStress.available(store.capabilities(deviceId))

    /** Whether a calibration is kept for the band: its stress measuring can be switched on without a new one. */
    fun stressCalibrated(deviceId: String): Boolean = store.stressCalibration(deviceId) != null

    /** Keeps [calibration] and switches the band's stress measuring on from it; false where no link is held, and it goes at the band's next link. */
    suspend fun saveStressCalibration(deviceId: String, calibration: HuaweiStressCalibration): Boolean {
        store.putStressCalibration(deviceId, calibration)
        return save(deviceId, store.choices(deviceId).copy(autoStress = true), stress = true)
    }

    /** Which of the wearer's choices the band takes. */
    fun takes(deviceId: String): Set<Int> {
        val capabilities = store.capabilities(deviceId)
        return HuaweiChoices().settings().filter { HuaweiBandSettings.supported(it, capabilities) }.map { it.commandId }.toSet()
    }

    /**
     * Keeps [choices] and sends them over the band's held link; false where no link is held,
     * and they go at the band's next link.
     */
    suspend fun save(deviceId: String, choices: HuaweiChoices): Boolean =
        save(deviceId, choices, stress = store.choices(deviceId).autoStress != choices.autoStress || !store.choicesSent(deviceId))

    /** [stress]: whether the stress choice goes too. It carries the calibration, so it goes only when it changed, not with every other choice. */
    private suspend fun save(deviceId: String, choices: HuaweiChoices, stress: Boolean): Boolean {
        store.putChoices(deviceId, choices, sent = false)
        val link = held.grantedLink(deviceId) ?: return false.also { log.log("choices kept, sent at the band's next link") }
        val capabilities = store.capabilities(deviceId)
        send(link, capabilities, choices.settings(), "choices")
        if (stress) sendStress(link, capabilities, deviceId, choices.autoStress)
        store.putChoicesSent(deviceId, true)
        return true
    }

    /**
     * Switches the band's stress measuring as the wearer chose: on from the calibration kept, off,
     * or nothing where they never chose or no calibration is kept. A band that reads the mood
     * switches that with it over DataSync, and is switched off there alone, as Gadgetbridge does.
     */
    private suspend fun sendStress(link: HuaweiLink, capabilities: HuaweiCapabilities, deviceId: String, on: Boolean?) {
        if (on == null || !HuaweiStress.available(capabilities)) return
        val calibration = store.stressCalibration(deviceId)
        if (on && calibration == null) {
            log.log("stress: not switched on, no calibration kept")
            return
        }
        val emotions = HuaweiStress.switchesEmotions(capabilities)
        if (emotions) link.send(HuaweiDataSync.SERVICE, HuaweiDataSync.CONFIG, HuaweiStress.emotions(on))
        log.log("stress: switched ${if (on) "on" else "off"}${if (emotions) ", mood with it" else ""}")
        when {
            on && calibration != null -> send(link, capabilities, listOf(HuaweiStress.on(calibration)), "stress on")
            !on && !emotions -> send(link, capabilities, listOf(HuaweiStress.off()), "stress off")
        }
    }

    /** The Huawei ID named for the band; null for none. */
    fun account(deviceId: String): String? = store.account(deviceId)

    /**
     * Keeps [account] as the band's Huawei ID, or none for null. A band is told its account as a
     * session begins ([HuaweiBandSetup]), so a held link is let go and the next one, dialled at
     * once, tells it; false where no link is held, and the band hears at its next one. A band
     * told another account than it holds asks its wearer before it switches.
     */
    fun saveAccount(deviceId: String, account: String?): Boolean {
        store.putAccount(deviceId, account)
        val link = held.linkFor(deviceId) ?: return false.also { log.log("account ${if (account == null) "cleared" else "kept"}, told at the band's next link") }
        log.log("account ${if (account == null) "cleared" else "kept"}, the held link let go to tell the band")
        held.retire(deviceId, link)
        return true
    }

    /** The settings that follow the app, as the band takes them now. */
    internal fun followed(capabilities: HuaweiCapabilities): List<HuaweiSetting> = buildList {
        val profile = bodyProfile.declared()
        val body = HuaweiBody(
            heightCm = profile.heightCm?.roundToInt(),
            weightKg = profile.weightKg,
            birthDate = null,
            age = profile.ageYears(today()),
            female = profile.sex?.let { it == BiologicalSex.FEMALE },
        )
        add(HuaweiBandSettings.userInfo(body, capabilities))
        goals.current()[DailyGoal.STEPS]?.let { add(HuaweiBandSettings.stepGoal(it)) }
        val phone = formats()
        add(HuaweiBandSettings.language(phone.languageTag, preferences.imperialUnits))
        add(HuaweiBandSettings.dateFormat(phone.dateOrder, phone.hours24))
    }

    /** Sends what of [settings] the band takes, and logs how many of [what] went and were answered. */
    private suspend fun send(link: HuaweiLink, capabilities: HuaweiCapabilities, settings: List<HuaweiSetting>, what: String) {
        val taken = settings.filter { HuaweiBandSettings.supported(it, capabilities) }
        var answered = 0
        for (setting in taken) {
            try {
                link.request(setting.serviceId, setting.commandId, setting.body, timeout = WAIT)
                answered++
            } catch (_: HuaweiTimeoutException) {
                log.log("setting %02x/%02x not answered".format(setting.serviceId, setting.commandId))
            }
        }
        log.log("settings ($what): ${taken.size} of ${settings.size} taken by the band, $answered answered")
    }

    private companion object {
        val WAIT = 2.seconds

        fun phoneFormats(context: Context): HuaweiPhoneFormats {
            val locale = Locale.getDefault()
            val country = locale.country.ifEmpty { locale.language }
            val order = when (runCatching { DateFormat.getDateFormatOrder(context).firstOrNull() }.getOrNull()) {
                'y' -> HuaweiDateOrder.YEAR_FIRST
                'M' -> HuaweiDateOrder.MONTH_FIRST
                else -> HuaweiDateOrder.DAY_FIRST
            }
            return HuaweiPhoneFormats("${locale.language}-${country.uppercase(Locale.ROOT)}", DateFormat.is24HourFormat(context), order)
        }
    }
}
