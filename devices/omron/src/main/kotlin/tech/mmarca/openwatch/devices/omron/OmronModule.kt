package tech.mmarca.openwatch.devices.omron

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

/** The Omron family's bindings, installed by the app's graph from this module: its family and its readings' mapping, both by its persisted name, its sync and its radio. */
@Module
@InstallIn(SingletonComponent::class)
abstract class OmronModule {

    // DeviceFamilies checks the key against the family's id.
    @Binds
    @IntoMap
    @StringKey("OMRON")
    abstract fun bindOmronDeviceFamily(impl: OmronDeviceFamily): DeviceFamily

    // What the measurement sink reads this family's kept readings back through.
    @Binds
    @IntoMap
    @StringKey("OMRON")
    abstract fun bindOmronMeasurementRecords(impl: OmronMeasurementRecords): MeasurementRecords

    @Binds
    @IntoSet
    abstract fun bindOmronSyncPort(impl: OmronSyncService): DeviceSyncPort

    @Binds
    @Singleton
    abstract fun bindOmronRadio(impl: GattOmronRadio): OmronRadio
}
