package tech.mmarca.openwatch.devices.fitbit

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.IntoSet
import dagger.multibindings.StringKey
import javax.inject.Singleton
import tech.mmarca.openwatch.StartupActor
import tech.mmarca.openwatch.devices.core.DeviceFamily
import tech.mmarca.openwatch.devices.core.measure.MeasurementRecords
import tech.mmarca.openwatch.devices.core.pairing.CompanionPresenceObserver
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort

/**
 * The Fitbit family's bindings, installed by the app's graph from this module: its family and its
 * measurements' mapping, both by its persisted name, its sync, its radio, and its recording,
 * which starts with the app and is told when Android sees a tracker.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class FitbitModule {

    // DeviceFamilies checks the key against the family's id.
    @Binds
    @IntoMap
    @StringKey("FITBIT")
    abstract fun bindFitbitDeviceFamily(impl: FitbitDeviceFamily): DeviceFamily

    // What the measurement sink reads this family's kept measurements back through.
    @Binds
    @IntoMap
    @StringKey("FITBIT")
    abstract fun bindFitbitMeasurementRecords(impl: FitbitMeasurementRecords): MeasurementRecords

    @Binds
    @IntoSet
    abstract fun bindFitbitSyncPort(impl: FitbitSyncService): DeviceSyncPort

    @Binds
    @Singleton
    abstract fun bindFitbitRadio(impl: GattFitbitRadio): FitbitRadio

    @Binds
    @Singleton
    abstract fun bindFitbitWakes(impl: AlarmFitbitWakes): FitbitWakes

    @Binds
    @IntoSet
    abstract fun bindFitbitPresence(impl: FitbitRecorder): CompanionPresenceObserver

    companion object {
        @Provides
        @IntoSet
        fun provideFitbitRecordingAtStart(recorder: FitbitRecorder) = StartupActor("fitbit recording", recorder::start)
    }
}
