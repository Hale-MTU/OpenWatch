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
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.devices.core.SharedGoals
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** How the phone writes dates and times, and its language: what the band is told to follow. */
data class HuaweiPhoneFormats(val languageTag: String, val hours24: Boolean, val dateOrder: HuaweiDateOrder)

/**
 * A band's settings. What follows the app (the wearer's body from the body profile, the step
 * goal the connected apps share, the units, and the phone's language and date and time formats)
 * is sent on every held link. The wearer's choices for the band ([HuaweiChoices]) are sent when
 * chosen, and once after pairing.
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

    private val log = DeviceLog("Huawei")

    override fun handles(packet: HuaweiPacket): Boolean = false

    override suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) = Unit

    override suspend fun whileHeld(device: BleSensorDevice, link: HuaweiLink) {
        val capabilities = store.capabilities(device.id)
        send(link, capabilities, followed(capabilities))
        if (!store.choicesSent(device.id)) {
            send(link, capabilities, store.choices(device.id).settings())
            store.putChoicesSent(device.id, true)
        }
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
    suspend fun save(deviceId: String, choices: HuaweiChoices): Boolean {
        store.putChoices(deviceId, choices, sent = false)
        val link = held.grantedLink(deviceId) ?: return false
        send(link, store.capabilities(deviceId), choices.settings())
        store.putChoicesSent(deviceId, true)
        return true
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
        val link = held.linkFor(deviceId) ?: return false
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

    private suspend fun send(link: HuaweiLink, capabilities: HuaweiCapabilities, settings: List<HuaweiSetting>) {
        for (setting in settings) {
            if (!HuaweiBandSettings.supported(setting, capabilities)) continue
            try {
                link.request(setting.serviceId, setting.commandId, setting.body, timeout = WAIT)
            } catch (_: HuaweiTimeoutException) {
                log.log("setting %02x/%02x not answered".format(setting.serviceId, setting.commandId))
            }
        }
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
