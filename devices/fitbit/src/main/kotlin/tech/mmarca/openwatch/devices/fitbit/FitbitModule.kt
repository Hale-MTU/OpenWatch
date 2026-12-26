package tech.mmarca.openwatch.devices.fitbit

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.IntoSet
import dagger.multibindings.StringKey
import javax.inject.Singleton
import tech.mmarca.openwatch.devices.core.DeviceFamily
import tech.mmarca.openwatch.devices.core.measure.MeasurementRecords
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort

/**
 * The Fitbit family's bindings, installed by the app's graph from this module: its family and its
 * measurements' mapping, both by its persisted name, its sync and its radio.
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
}
