package com.venusta.app.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val manager = SyncManager.get(applicationContext)
        if (!manager.hasConnection()) return Result.success()
        return if (manager.syncNow().isSuccess) Result.success() else Result.retry()
    }
}

internal const val SYNC_WORK = "venusta-sync"

/**
 * Asks for a sync as soon as there is a network. It takes the place of an earlier request: after a failure that one
 * waits longer and longer, up to hours, and a new edit must not wait with it.
 */
internal fun requestSync(work: WorkManager) {
    val request = OneTimeWorkRequestBuilder<SyncWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
    work.enqueueUniqueWork(SYNC_WORK, ExistingWorkPolicy.REPLACE, request)
}
