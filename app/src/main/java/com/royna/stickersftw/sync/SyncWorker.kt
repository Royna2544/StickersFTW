package com.royna.stickersftw.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Runs one sync, so that a change made just before the app is closed still
 * reaches Drive. */
class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = when (PackSync.get(applicationContext).run()) {
        PackSync.Outcome.Done -> Result.success()
        PackSync.Outcome.TryAgain -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
    }

    companion object {
        private const val NAME = "pack-sync"
        private const val MAX_ATTEMPTS = 5
        private val scope = CoroutineScope(Dispatchers.Default)

        internal fun enqueue(context: Context, sync: PackSync, soon: Boolean, anyNetwork: Boolean) {
            scope.launch {
                val network = if (anyNetwork || sync.mayUseMobileData()) NetworkType.CONNECTED else NetworkType.UNMETERED
                val request = OneTimeWorkRequestBuilder<SyncWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .apply { if (!soon) setInitialDelay(5, TimeUnit.SECONDS) }
                    .build()
                // A run in progress may have passed the pack that changed, so
                // it is followed by another. One still waiting has not.
                val policy = if (sync.isRunning) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
                WorkManager.getInstance(context).enqueueUniqueWork(NAME, policy, request)
            }
        }

        internal fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
