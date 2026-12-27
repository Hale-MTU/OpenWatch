package tech.mmarca.openwatch.devices.phoneuse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.PowerManager
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import tech.mmarca.healthcalculations.insights.PhoneUse
import tech.mmarca.healthcalculations.insights.SleepStageEstimator
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.DeviceFamilies
import tech.mmarca.openwatch.devices.core.DeviceFeature

/** When the phone was in use, for the nights estimated on it: whoever uses it is awake. */
fun interface PhoneUses {
    /** The uses that touch `[from, to)`, one still going on up to now. */
    fun between(from: Instant, to: Instant): List<PhoneUse.Use>

    companion object {
        /** Knows of none. */
        val None = PhoneUses { _, _ -> emptyList() }
    }
}

/**
 * Keeps when the phone was unlocked and when its screen went dark again, and nothing of what was
 * done in between: only at the hours of a night, only while a device is registered whose nights the
 * phone estimates ([DeviceFeature.NIGHT_ESTIMATED]), and for [KEPT] at most. On this phone alone:
 * its file moves to no new one.
 *
 * As [android.content.Intent.ACTION_USER_PRESENT] says it, so a screen that lights up for a
 * notification, or the time read on the lock screen, is no use. The receiver lives as long as the
 * app's process, which a watch in range keeps; what happens without it is not seen.
 */
@Singleton
class PhoneUseLog(
    private val prefs: SharedPreferences,
    private val estimatesNights: () -> Boolean,
    private val now: () -> Instant,
    private val zone: () -> ZoneId,
) : PhoneUses {

    // A provider: the families take the nights' estimates, which take this.
    @Inject
    constructor(@ApplicationContext context: Context, registry: DeviceRegistry, families: Provider<DeviceFamilies>) : this(
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE),
        estimatesNights = { registry.devices.any { it.enabled && DeviceFeature.NIGHT_ESTIMATED in families.get().features(it) } },
        now = Instant::now,
        zone = ZoneId::systemDefault,
    )

    private var unlockedAt: Instant? = null

    /** Listens for the phone being unlocked and going dark. Both are system broadcasts: no export flag, no permission. */
    fun start(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    // Android may hold a broadcast back from a sleeping app: an unlock that comes with the screen dark is an old one.
                    Intent.ACTION_USER_PRESENT -> if (power?.isInteractive != false) unlocked()
                    Intent.ACTION_SCREEN_OFF -> wentDark()
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_PRESENT).apply { addAction(Intent.ACTION_SCREEN_OFF) })
    }

    @Synchronized
    internal fun unlocked() {
        if (!estimatesNights()) {
            unlockedAt = null
            if (prefs.contains(KEY)) prefs.edit { remove(KEY) }
            return
        }
        if (unlockedAt == null) unlockedAt = now()
    }

    @Synchronized
    internal fun wentDark() {
        val from = unlockedAt ?: return
        unlockedAt = null
        val to = now()
        val since = to - KEPT
        val kept = stored().filter { it.to > since }
        val used = PhoneUse.Use(from, to).takeIf { from < to && (ofANight(from) || ofANight(to)) }
        prefs.edit { putString(KEY, (kept + listOfNotNull(used)).joinToString(";") { "${it.from.epochSecond},${it.to.epochSecond}" }) }
    }

    @Synchronized
    override fun between(from: Instant, to: Instant): List<PhoneUse.Use> {
        val at = now()
        val going = unlockedAt?.takeIf { it < at }?.let { PhoneUse.Use(it, at) }
        return (stored() + listOfNotNull(going)).filter { it.to > from && it.from < to }
    }

    private fun ofANight(time: Instant): Boolean = SleepStageEstimator.nightDateOf(time, zone().rules.getOffset(time)) != null

    private fun stored(): List<PhoneUse.Use> = prefs.getString(KEY, null).orEmpty().split(';').mapNotNull { said ->
        val (from, to) = said.split(',').mapNotNull(String::toLongOrNull).takeIf { it.size == 2 } ?: return@mapNotNull null
        PhoneUse.Use(Instant.ofEpochSecond(from), Instant.ofEpochSecond(to))
    }

    private companion object {
        /** Also named in the app's data_extraction_rules.xml. */
        const val FILE = "phone_use"
        const val KEY = "uses"

        /** A night is estimated again until its hours are over, and by a watch that comes back in range the day after. */
        val KEPT: Duration = Duration.ofDays(2)
    }
}
