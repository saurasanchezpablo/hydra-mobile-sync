package gg.hydralauncher.mobile.core.saves

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import gg.hydralauncher.mobile.core.data.repository.SaveSyncRepository

@Module
@InstallIn(SingletonComponent::class)
internal abstract class SavesModule {
    @Binds abstract fun saveSync(impl: EngineSaveSyncRepository): SaveSyncRepository
}
