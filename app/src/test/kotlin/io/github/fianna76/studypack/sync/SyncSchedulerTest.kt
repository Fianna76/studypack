package io.github.fianna76.studypack.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SyncSchedulerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var settings: SyncSettings
    private lateinit var scheduler: SyncScheduler
    private var now = 0L

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        settings = SyncSettings(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "sync.preferences_pb") }, "test-phone")
        scheduler = SyncScheduler(context, settings, scope, clock = { now })
        scheduler.start()
    }

    @After
    fun tearDown() = scope.cancel()

    private fun work(name: String): List<WorkInfo> = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    private fun active(name: String) = work(name).filter { !it.state.isFinished }

    /** Waits for the settings flow to reach the scheduler. */
    private fun eventually(check: () -> Boolean) = runBlocking {
        withTimeout(5_000) {
            while (!check()) kotlinx.coroutines.delay(20)
        }
    }

    private fun enable(wifiOnly: Boolean = true) = runBlocking {
        settings.save("https://example.invalid/exec", "test-token", "test-phone", wifiOnly = wifiOnly, enabled = true)
    }

    @Test
    fun switchingSyncOnSchedulesAnHourlySyncOnWifi() {
        enable()
        eventually { active(SyncScheduler.PERIODIC_WORK).isNotEmpty() }
        val info = active(SyncScheduler.PERIODIC_WORK).single()
        assertEquals(NetworkType.UNMETERED, info.constraints.requiredNetworkType)
        assertEquals(60 * 60 * 1000L, info.periodicityInfo!!.repeatIntervalMillis)
    }

    @Test
    fun allowingMobileDataChangesTheConstraint() {
        enable(wifiOnly = false)
        eventually { active(SyncScheduler.PERIODIC_WORK).singleOrNull()?.constraints?.requiredNetworkType == NetworkType.CONNECTED }
    }

    @Test
    fun switchingSyncOffCancelsAllScheduledWork() {
        enable()
        eventually { active(SyncScheduler.PERIODIC_WORK).isNotEmpty() }
        scheduler.requestSync()
        eventually { work(SyncScheduler.ONE_OFF_WORK).isNotEmpty() }

        runBlocking { settings.setEnabled(false) }

        eventually { active(SyncScheduler.PERIODIC_WORK).isEmpty() && active(SyncScheduler.ONE_OFF_WORK).isEmpty() }
    }

    @Test
    fun openingTheAppRequestsASyncAtMostEveryFiveMinutes() {
        enable()
        eventually { active(SyncScheduler.PERIODIC_WORK).isNotEmpty() }
        scheduler.onAppOpened()
        eventually { work(SyncScheduler.ONE_OFF_WORK).isNotEmpty() }
        val first = work(SyncScheduler.ONE_OFF_WORK).map { it.id }.toSet()

        now += 60_000
        scheduler.onAppOpened()
        Thread.sleep(200)
        assertEquals(first, work(SyncScheduler.ONE_OFF_WORK).map { it.id }.toSet())
    }

    @Test
    fun nothingIsQueuedWhileSyncIsOff() {
        scheduler.requestSync()
        scheduler.onAppOpened()
        Thread.sleep(200)
        assertEquals(emptyList<WorkInfo>(), work(SyncScheduler.ONE_OFF_WORK))
        assertEquals(emptyList<WorkInfo>(), work(SyncScheduler.PERIODIC_WORK))
    }
}
