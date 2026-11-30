package io.github.fianna76.studypack.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * When sync runs: every hour (on Wi-Fi only, unless that is switched off), plus once when the app
 * opens (at most every 5 minutes), when a quiz finishes, and on "Sync now". Turning sync off
 * cancels all of it. No expedited work: nothing here is urgent.
 */
class SyncScheduler(
    context: Context,
    private val settings: SyncSettings,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val lastOpenSync = AtomicLong(Long.MIN_VALUE)

    /** WorkManager initialises itself at app start; `null` where it is not set up (unit tests). */
    private val workManager: WorkManager?
        get() = try {
            WorkManager.getInstance(appContext)
        } catch (e: IllegalStateException) {
            null
        }

    /**
     * Keeps the hourly sync in step with the settings, for as long as the app process lives.
     * WorkManager is only touched while sync is on or when it is switched off, so an app that
     * never uses sync never starts it. (A scheduled run that finds sync off cancels itself too.)
     */
    fun start() {
        scope.launch {
            var wasActive = false
            settings.config
                .map { it.isActive to it.wifiOnly }
                .distinctUntilChanged()
                .collect { (active, wifiOnly) ->
                    if (active) schedulePeriodic(wifiOnly) else if (wasActive) cancelAll()
                    wasActive = active
                }
        }
    }

    /** A sync soon, on the allowed network (after a quiz, or when the app opens). */
    fun requestSync() {
        scope.launch {
            val config = settings.current()
            if (!config.isActive) return@launch
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints(config.wifiOnly))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            workManager?.enqueueUniqueWork(ONE_OFF_WORK, ExistingWorkPolicy.KEEP, request)
        }
    }

    /**
     * "Sync now": runs straight away on any network, replacing a sync that is waiting for Wi-Fi.
     * With no connection at all it fails and says so, then retries with backoff.
     */
    fun syncNow() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        workManager?.enqueueUniqueWork(ONE_OFF_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    /** Called when the app comes to the foreground; syncs at most once every 5 minutes. */
    fun onAppOpened() {
        val now = clock()
        val last = lastOpenSync.get()
        if (last != Long.MIN_VALUE && now - last < OPEN_DEBOUNCE_MS) return
        if (lastOpenSync.compareAndSet(last, now)) requestSync()
    }

    /** Whether a sync is running now. */
    val running: Flow<Boolean>
        get() = workManager
            ?.getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(PERIODIC_WORK, ONE_OFF_WORK))
            ?.map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
            ?.distinctUntilChanged()
            ?: flowOf(false)

    private fun schedulePeriodic(wifiOnly: Boolean) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(constraints(wifiOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        workManager?.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancelAll() {
        workManager?.apply {
            cancelUniqueWork(PERIODIC_WORK)
            cancelUniqueWork(ONE_OFF_WORK)
        }
    }

    private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    companion object {
        const val PERIODIC_WORK = "drive-sync"
        const val ONE_OFF_WORK = "drive-sync-now"
        private const val BACKOFF_SECONDS = 30L
        private const val OPEN_DEBOUNCE_MS = 5 * 60 * 1000L
    }
}
