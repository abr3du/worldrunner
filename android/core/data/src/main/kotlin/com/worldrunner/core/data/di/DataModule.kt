package com.worldrunner.core.data.di

import com.worldrunner.core.data.AuthRepository
import com.worldrunner.core.data.RecordedRunSource
import com.worldrunner.core.data.RunRepository
import com.worldrunner.core.data.RunnerRepository
import com.worldrunner.core.data.StandingsRepository
import com.worldrunner.core.data.TeamRepository
import com.worldrunner.core.data.WorldrunnerAuthRepository
import com.worldrunner.core.data.WorldrunnerRunRepository
import com.worldrunner.core.data.WorldrunnerRunnerRepository
import com.worldrunner.core.data.WorldrunnerStandingsRepository
import com.worldrunner.core.data.WorldrunnerTeamRepository
import com.worldrunner.core.data.health.HealthConnectRunSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

/** Binds persistent repositories (synced to the Cloudflare Workers API when signed in) and Health Connect. */
@Module
@InstallIn(SingletonComponent::class)
abstract class DataModule {
    @Binds abstract fun authRepository(impl: WorldrunnerAuthRepository): AuthRepository
    @Binds abstract fun runnerRepository(impl: WorldrunnerRunnerRepository): RunnerRepository
    @Binds abstract fun runRepository(impl: WorldrunnerRunRepository): RunRepository
    @Binds abstract fun teamRepository(impl: WorldrunnerTeamRepository): TeamRepository
    @Binds abstract fun standingsRepository(impl: WorldrunnerStandingsRepository): StandingsRepository
    @Binds abstract fun recordedRunSource(impl: HealthConnectRunSource): RecordedRunSource

    companion object {
        @Provides @Singleton
        fun clock(): Clock = Clock.systemDefaultZone()
    }
}
