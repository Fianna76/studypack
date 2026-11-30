package io.github.fianna76.studypack.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.fianna76.studypack.StudyPackApplication

/** Runs one [SyncEngine.sync] for WorkManager, periodic or one-off (see [SyncScheduler]). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? StudyPackApplication)?.container ?: return Result.failure()
        val outcome = container.syncEngine.sync(finalAttempt = runAttemptCount >= MAX_ATTEMPTS - 1)
        // Left over from before sync was switched off (if the app was killed before it could cancel).
        if (outcome == SyncOutcome.NotConfigured) container.syncScheduler.cancelAll()
        return resultFor(outcome, runAttemptCount)
    }

    companion object {
        /** Attempts per run, counting the first, before a temporary problem is left to the next scheduled sync. */
        const val MAX_ATTEMPTS = 5

        fun resultFor(outcome: SyncOutcome, runAttemptCount: Int): Result = when (outcome) {
            SyncOutcome.NotConfigured, is SyncOutcome.Done -> Result.success()
            is SyncOutcome.Failed -> Result.failure()
            is SyncOutcome.Retry -> if (runAttemptCount >= MAX_ATTEMPTS - 1) Result.failure() else Result.retry()
        }
    }
}
