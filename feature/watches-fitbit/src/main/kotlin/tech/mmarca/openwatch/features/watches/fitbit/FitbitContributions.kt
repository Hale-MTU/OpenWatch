package tech.mmarca.openwatch.features.watches.fitbit

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import javax.inject.Inject
import tech.mmarca.openwatch.core.presentation.AppVersionName
import tech.mmarca.openwatch.core.presentation.ScreenError
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncUiState
import tech.mmarca.openwatch.devices.fitbit.FitbitLog
import tech.mmarca.openwatch.devices.fitbit.FitbitOnboardFailure
import tech.mmarca.openwatch.devices.fitbit.FitbitOnboardOutcome
import tech.mmarca.openwatch.devices.fitbit.FitbitOnboardStep
import tech.mmarca.openwatch.devices.fitbit.OnboardFitbitTrackerUseCase
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.features.device.DevicePanelActions
import tech.mmarca.openwatch.features.device.DevicePanelContribution
import tech.mmarca.openwatch.features.device.WatchOnboardResult
import tech.mmarca.openwatch.features.device.WatchOnboarding
import tech.mmarca.openwatch.features.device.WatchPairingField
import tech.mmarca.openwatch.features.watches.WatchDevicePanel
import tech.mmarca.openwatch.features.watches.WatchOnboardNotice
import tech.mmarca.openwatch.features.watches.syncDetailsReport
import tech.mmarca.openwatch.navigation.WatchNotifications
import tech.mmarca.openwatch.ui.theme.OpenWatchTheme
import tech.mmarca.openwatch.ui.theme.Spacing

/** The Fitbit tracker's part of the device screen: its panel. */
class FitbitDevicePanel @Inject constructor() : DevicePanelContribution {
    @Composable
    override fun Panel(
        device: BleSensorDevice,
        sync: DeviceSyncUiState,
        actions: DevicePanelActions,
        content: @Composable (WatchDevicePanel) -> Unit,
    ) {
        FitbitTrackerPanelRoute(
            device = device,
            sync = sync,
            onSync = actions.onSync,
            onAllowSyncGrants = actions.onAllowSyncGrants,
            onOpenNotifications = { actions.host.navigate(WatchNotifications(device.id)) },
            content = content,
        )
    }
}

/**
 * A Fitbit tracker's pairing for the add-a-watch flow. Its one field is the tracker's key, which
 * it cannot do without: the session it opens is the pairing.
 */
class FitbitWatchOnboarding @Inject constructor(
    private val onboardFitbitTracker: OnboardFitbitTrackerUseCase,
    @param:AppVersionName private val versionName: String,
) : WatchOnboarding {

    override val pairingField: WatchPairingField = WatchPairingField(
        label = R.string.fitbit_pair_key_label,
        supporting = R.string.fitbit_pair_key_hint,
    )

    override suspend fun onboard(
        device: BleDiscoveredDevice,
        displayName: String,
        kind: BleDeviceKind,
        pairingInput: String,
        onStep: (Int) -> Unit,
    ): WatchOnboardResult {
        // What the log says from here on is this attempt's: a failure hands it over.
        val mark = FitbitLog.mark()
        return when (val outcome = onboardFitbitTracker(device, displayName, pairingInput, kind) { onStep(it.ordinal) }) {
            is FitbitOnboardOutcome.Succeeded ->
                WatchOnboardResult.Paired(notice = if (outcome.associated) null else WatchOnboardNotice.NO_COMPANION)

            is FitbitOnboardOutcome.Failed -> WatchOnboardResult.Failed(
                ScreenError.Text(outcome.reason.messageRes()),
                details = syncDetailsReport("Fitbit pairing details", versionName, FitbitLog.lines(since = mark)),
            )
        }
    }

    @Composable
    override fun Steps(step: Int?) = FitbitPairSteps(step?.let(FitbitOnboardStep.entries::getOrNull))
}

/** Why a pairing did not finish, as the wearer is told it. */
@StringRes
internal fun FitbitOnboardFailure.messageRes(): Int = when (this) {
    FitbitOnboardFailure.NO_KEY -> R.string.fitbit_pair_no_key
    FitbitOnboardFailure.NOT_A_KEY -> R.string.fitbit_pair_not_a_key
    FitbitOnboardFailure.OTHER_KEY -> R.string.fitbit_pair_other_key
    FitbitOnboardFailure.NOT_SET_UP -> R.string.fitbit_pair_not_set_up
    FitbitOnboardFailure.KEY_REFUSED -> R.string.fitbit_pair_key_refused
    FitbitOnboardFailure.BOND_REFUSED -> R.string.fitbit_pair_bond_refused
    FitbitOnboardFailure.UNREACHABLE -> R.string.fitbit_pair_unreachable
    FitbitOnboardFailure.BUSY -> R.string.fitbit_pair_busy
}

/** The Fitbit trackers' contributions to the generic screens, by the family's persisted name. */
@Module
@InstallIn(SingletonComponent::class)
internal interface FitbitFeatureModule {
    @Binds
    @IntoMap
    @StringKey("FITBIT")
    fun bindPanel(panel: FitbitDevicePanel): DevicePanelContribution

    @Binds
    @IntoMap
    @StringKey("FITBIT")
    fun bindOnboarding(onboarding: FitbitWatchOnboarding): WatchOnboarding
}

/** The pairing's steps, as a checklist. [step] is null before the first. */
@Composable
internal fun FitbitPairSteps(step: FitbitOnboardStep?) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(text = stringResource(R.string.fitbit_pair_title), style = MaterialTheme.typography.labelLarge)
        Text(
            text = stringResource(R.string.fitbit_pair_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.padding(top = Spacing.xs))
        FitbitOnboardStep.entries.forEach { entry ->
            StepRow(stringResource(entry.labelRes()), active = entry == step, done = step != null && entry < step)
        }
        Text(
            text = stringResource(R.string.fitbit_step_associating_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Spacing.xxxl),
        )
    }
}

@StringRes
private fun FitbitOnboardStep.labelRes(): Int = when (this) {
    FitbitOnboardStep.CONNECTING -> R.string.fitbit_step_connecting
    FitbitOnboardStep.BONDING -> R.string.fitbit_step_bonding
    FitbitOnboardStep.PAIRING -> R.string.fitbit_step_pairing
    FitbitOnboardStep.READING -> R.string.fitbit_step_reading
    FitbitOnboardStep.ASSOCIATING -> R.string.fitbit_step_associating
}

@Composable
private fun StepRow(label: String, active: Boolean, done: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (active) {
            CircularProgressIndicator(modifier = Modifier.size(Spacing.lg), strokeWidth = ProgressStroke)
        } else {
            Icon(
                imageVector = if (done) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                modifier = Modifier.size(StepIconSize),
                tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun FitbitPairStepsPreview() {
    OpenWatchTheme { FitbitPairSteps(FitbitOnboardStep.PAIRING) }
}

private val ProgressStroke = 2.dp
private val StepIconSize = 18.dp
