package tech.mmarca.openwatch.devices.huawei

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.IntoSet
import dagger.multibindings.StringKey
import javax.inject.Singleton
import tech.mmarca.openwatch.devices.core.DeviceFamily
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort

/** The Huawei family's bindings, installed by the app's graph from this module: its family, its sync and its radio. */
@Module
@InstallIn(SingletonComponent::class)
abstract class HuaweiModule {

    // DeviceFamilies checks the key against the family's id.
    @Binds
    @IntoMap
    @StringKey("HUAWEI")
    abstract fun bindHuaweiDeviceFamily(impl: HuaweiDeviceFamily): DeviceFamily

    @Binds
    @IntoSet
    abstract fun bindHuaweiSyncPort(impl: HuaweiSyncService): DeviceSyncPort

    @Binds
    @Singleton
    abstract fun bindHuaweiRadio(impl: AndroidHuaweiRadio): HuaweiRadio
}
