package com.worldrunner.core.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.worldrunner.core.data.RecordedRunAvailability
import com.worldrunner.core.data.RecordedRunSource
import com.worldrunner.core.data.WorldrunnerStore
import com.worldrunner.core.model.Week
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SyncWorkerEntryPoint {
    fun store(): WorldrunnerStore
    fun recordedRunSource(): RecordedRunSource
    fun clock(): Clock
}

/**
 * Background worker that:
 * 1) Automatically imports new Health Connect runs when auto-import & background read permission are granted.
 * 2) Flushes any queued Pending runs to the Worldrunner server and refreshes Team Standings (AD-4).
 */
class RunSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val entry = EntryPointAccessors.fromApplication(applicationContext, SyncWorkerEntryPoint::class.java)
        val store = entry.store()
        val recordedRuns = entry.recordedRunSource()
        val clock = entry.clock()

        if (store.session.value.autoImportEnabled &&
            recordedRuns.availability() == RecordedRunAvailability.Available &&
            runCatching { recordedRuns.hasBackgroundPermissions() }.getOrDefault(false)
        ) {
            val today = LocalDate.now(clock)
            val currentWeek = Week.containing(today)
            val prevWeek = currentWeek.previous()
            val earliestOpen = if (prevWeek.isOpenAt(clock.instant())) prevWeek.monday else currentWeek.monday
            val since = earliestOpen.atStartOfDay(clock.zone).toInstant()
            runCatching {
                val recordings = recordedRuns.read(since)
                store.importRuns(recordings)
                store.markAutoImportCompleted()
            }
        }

        val syncResult = store.syncAll()
        // A Run can still be Pending after a sync that otherwise succeeded, so retry with backoff.
        return if (syncResult.isSuccess && !store.hasRunsToSync()) Result.success() else Result.retry()
    }
}

@Singleton
class AutoSyncScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    /** Schedules or cancels periodic 6-hour background Health Connect import + server sync. */
    fun setPeriodicSyncEnabled(enabled: Boolean) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            if (enabled) {
                val request = PeriodicWorkRequestBuilder<RunSyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            }
        }
    }

    /**
     * Schedules a network-constrained outbox flush when a Run is queued offline. Keeps work already
     * scheduled: a failing flush calls this itself, and replacing it would restart it at once, without
     * backoff, for as long as the server rejects it.
     */
    fun enqueueOutboxFlush() {
        runCatching {
            val request = OneTimeWorkRequestBuilder<RunSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(OUTBOX_WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }

    private companion object {
        const val PERIODIC_WORK_NAME = "worldrunner-periodic-sync"
        const val OUTBOX_WORK_NAME = "worldrunner-outbox-flush"
    }
}
