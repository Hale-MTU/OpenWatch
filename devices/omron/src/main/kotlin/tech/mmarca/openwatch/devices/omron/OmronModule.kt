package tech.mmarca.openwatch.devices.omron

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import javax.inject.Singleton
import tech.mmarca.openwatch.devices.core.DeviceFamily

/** The Omron family's bindings, installed by the app's graph from this module: its family, by its persisted name, and its radio. */
@Module
@InstallIn(SingletonComponent::class)
abstract class OmronModule {

    // DeviceFamilies checks the key against the family's id.
    @Binds
    @IntoMap
    @StringKey("OMRON")
    abstract fun bindOmronDeviceFamily(impl: OmronDeviceFamily): DeviceFamily

    @Binds
    @Singleton
    abstract fun bindOmronRadio(impl: GattOmronRadio): OmronRadio
}
