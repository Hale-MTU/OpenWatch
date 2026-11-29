package tech.mmarca.openwatch.wear.vendor.samsung

import android.content.Context
import java.time.Year
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import tech.mmarca.healthcalculations.preferences.BiologicalSex
import tech.mmarca.healthcalculations.preferences.BodyProfile
import tech.mmarca.openwatch.wear.SpotKind
import tech.mmarca.openwatch.wear.sources.BodyCompositionReading
import tech.mmarca.openwatch.wear.sources.EcgSample
import tech.mmarca.openwatch.wear.sources.PlatformSpots
import tech.mmarca.openwatch.wear.sources.SpotSource

/**
 * The Samsung platform's ECG and body composition trackers, which only some
 * watches have: the platform lists its tracker types, and the answer is kept
 * ([SamsungTrackerTypes]). It is asked only through [refresh], when the
 * wearer opens the measure list, never at the service's start, so a wearer
 * who never looks at the list never has the platform bound for it.
 */
internal class SamsungPlatformSpots(private val context: Context, private val feed: SamsungHeartRateFeed) : PlatformSpots {

    /** The first read loads the kept answer's file. */
    private val kinds: MutableStateFlow<Set<SpotKind>> by lazy { MutableStateFlow(kindsOf(SamsungTrackerTypes.read(context))) }

    private val ecgSource: SpotSource<EcgSample> by lazy { SamsungSpotSource.ecg(feed) }

    override val listed: StateFlow<Set<SpotKind>>
        get() = kinds

    override fun refresh() = SamsungTrackerTypes.refresh(context) { kinds.value = kindsOf(it) }

    override val permission: String
        get() = SamsungPermissions.additionalHealthData

    override fun ecg(): SpotSource<EcgSample> = ecgSource

    override fun takes(profile: BodyProfile): Boolean = platformProfile(profile) != null

    override fun bodyComposition(profile: BodyProfile): SpotSource<BodyCompositionReading>? =
        platformProfile(profile)?.let { SamsungSpotSource.bodyComposition(feed, it) }

    private fun kindsOf(types: Set<String>): Set<SpotKind> = buildSet {
        if (SamsungHealthPlatform.TRACKER_ECG in types) add(SpotKind.ECG)
        if (SamsungHealthPlatform.TRACKER_BIA in types) add(SpotKind.BODY_COMPOSITION)
    }

    /** The wearer as the platform takes them, from the profile the phone sent; null while any of the four is missing. */
    private fun platformProfile(profile: BodyProfile): SamsungHealthPlatform.UserProfile? {
        val height = profile.heightCm ?: return null
        val weight = profile.weightKg ?: return null
        val birthYear = profile.birthYear ?: return null
        val sex = profile.sex ?: return null
        return SamsungHealthPlatform.UserProfile(
            heightCm = height.toFloat(),
            weightKg = weight.toFloat(),
            male = sex == BiologicalSex.MALE,
            ageYears = (Year.now().value - birthYear).coerceAtLeast(0),
        )
    }
}
