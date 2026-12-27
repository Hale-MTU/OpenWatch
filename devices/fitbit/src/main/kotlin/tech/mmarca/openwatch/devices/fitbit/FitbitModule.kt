package tech.mmarca.openwatch.devices.fitbit

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.IntoSet
import dagger.multibindings.StringKey
import java.time.Instant
import javax.inject.Singleton
import tech.mmarca.openwatch.StartupActor
import tech.mmarca.openwatch.devices.core.DeviceFamily
import tech.mmarca.openwatch.devices.core.measure.MeasurementRecords
import tech.mmarca.openwatch.devices.core.pairing.CompanionPresenceObserver
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort
import tech.mmarca.openwatch.devices.notifications.NotificationSink

/**
 * The Fitbit family's bindings, installed by the app's graph from this module: its family and its
 * measurements' mapping, both by its persisted name, its sync, its radio, its held links,
 * which are told when Android sees a tracker, and its recording,
 * its notifications, its workouts' GPS and its directions, which start with the app.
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
    abstract fun bindFitbitPresence(impl: FitbitHold): CompanionPresenceObserver

    @Binds
    @IntoSet
    abstract fun bindFitbitNotificationSink(impl: FitbitNotificationRelay): NotificationSink

    @Binds
    abstract fun bindFitbitNotificationTexts(impl: ResourceFitbitNotificationTexts): FitbitNotificationTexts

    companion object {
        // One for all that send a tracker records, or two of them would share an id.
        @Provides
        @Singleton
        fun provideFitbitRecordIds() = FitbitRecordIds { Instant.now().epochSecond }

        @Provides
        @IntoSet
        fun provideFitbitRecordingAtStart(recorder: FitbitRecorder) = StartupActor("fitbit recording", recorder::start)

        @Provides
        @IntoSet
        fun provideFitbitNotificationsAtStart(relay: FitbitNotificationRelay) = StartupActor("fitbit notifications", relay::start)

        @Provides
        @IntoSet
        fun provideFitbitGpsAtStart(relay: FitbitGpsRelay) = StartupActor("fitbit gps", relay::start)

        @Provides
        @IntoSet
        fun provideFitbitDirectionsAtStart(relay: FitbitDirectionsRelay) = StartupActor("fitbit directions", relay::start)
    }
}
