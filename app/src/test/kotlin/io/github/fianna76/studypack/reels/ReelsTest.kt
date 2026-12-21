package io.github.fianna76.studypack.reels

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.fianna76.studypack.alarm.ChallengeRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.flow.first

class ReelsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val store by lazy {
        ReelsStore(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "reels.preferences_pb") })
    }

    @After
    fun tearDown() = scope.cancel()

    private val minute = ReelsSettings.MINUTE
    private val on = ReelsSettings(enabled = true, graceMinutes = 10, intervalMinutes = 5)

    @Test
    fun graceThenIntervals() {
        var usage = ReelsUsage(day = 1)
        assertFalse(usage.isLocked(on))
        assertEquals(10 * minute, usage.remainingMs(on))
        repeat(200) { usage = ReelsBudget.watch(usage, 3_000) } // 10 min
        assertTrue("locks once the grace period is used", usage.isLocked(on))
        assertFalse("never locks while switched off", usage.isLocked(on.copy(enabled = false)))

        usage = ReelsBudget.unlock(usage, on)
        assertFalse(usage.isLocked(on))
        assertEquals(5 * minute, usage.remainingMs(on))
        assertEquals("a longer grace period no longer matters after an unlock", 5 * minute, usage.remainingMs(on.copy(graceMinutes = 60)))
        repeat(100) { usage = ReelsBudget.watch(usage, 3_000) }
        assertTrue(usage.isLocked(on))
    }

    @Test
    fun graceChangesApplyUntilTheFirstUnlock() {
        val usage = ReelsUsage(day = 1, watchedMs = 12 * minute)
        assertTrue(usage.isLocked(on))
        assertFalse(usage.isLocked(on.copy(graceMinutes = 15)))
        assertTrue("no free time asks straight away", ReelsUsage(day = 1).isLocked(on.copy(graceMinutes = 0)))
    }

    @Test
    fun longGapsOnlyCountAsOneStep() {
        val usage = ReelsBudget.watch(ReelsUsage(day = 1), 60 * minute)
        assertEquals(ReelsBudget.MAX_STEP_MS, usage.watchedMs)
        assertEquals(0, ReelsBudget.watch(ReelsUsage(day = 1), -5).watchedMs)
    }

    @Test
    fun aNewDayStartsAgain() {
        val yesterday = ReelsBudget.unlock(ReelsUsage(day = 1, watchedMs = 30 * minute, unlocks = 2), on)
        assertEquals(yesterday, ReelsBudget.forDay(yesterday, 1))
        assertEquals(ReelsUsage(day = 2), ReelsBudget.forDay(yesterday, 2))
    }

    @Test
    fun settingsAreBroughtIntoRange() {
        val s = ReelsSettings(graceMinutes = -3, intervalMinutes = 0, rules = ChallengeRules(requiredCorrect = 0)).normalized()
        assertEquals(0, s.graceMinutes)
        assertEquals(1, s.intervalMinutes)
        assertEquals(1, s.rules.requiredCorrect)
        assertEquals(ReelsSettings.MAX_MINUTES, ReelsSettings(intervalMinutes = 10_000).normalized().intervalMinutes)
    }

    @Test
    fun detectsReelsOnlyInInstagram() {
        val tab = ReelsDetector.Seen(ReelsDetector.REELS_TAB, visible = true, selected = true)
        val viewer = ReelsDetector.Seen(ReelsDetector.VIEWER_IDS.first(), visible = true)
        assertTrue(ReelsDetector.isReels(ReelsDetector.INSTAGRAM, listOf(tab)))
        assertTrue(ReelsDetector.isReels(ReelsDetector.INSTAGRAM, listOf(viewer)))
        assertFalse("the Reels tab button alone, not selected", ReelsDetector.isReels(ReelsDetector.INSTAGRAM, listOf(tab.copy(selected = false))))
        assertFalse("a viewer kept off screen", ReelsDetector.isReels(ReelsDetector.INSTAGRAM, listOf(viewer.copy(visible = false))))
        assertFalse(ReelsDetector.isReels("com.example.other", listOf(tab, viewer)))
        assertFalse(ReelsDetector.isReels(null, listOf(tab)))
        assertFalse(ReelsDetector.isReels(ReelsDetector.INSTAGRAM, emptyList()))
    }

    @Test
    fun storeCountsTimeLocksAndUnlocks() = runBlocking {
        val d = LocalDate.now().toEpochDay()
        store.saveSettings(on.copy(rules = ChallengeRules(requiredCorrect = 2)))
        assertEquals(on.copy(rules = ChallengeRules(requiredCorrect = 2)), store.currentSettings())

        assertEquals(4 * minute, store.addWatched(today = d, ms = 4 * minute).watchedMs)
        assertEquals(11 * minute, store.addWatched(today = d, ms = 7 * minute).watchedMs)
        assertTrue(store.currentUsage().isLocked(store.currentSettings()))

        val run = store.lock("Instagram Reels")
        assertEquals(2, run.rules.requiredCorrect)
        assertEquals("a second lock carries on with the same questions", run.seed, store.lock("again").seed)
        store.recordAnswer(true)
        val done = store.recordAnswer(true)
        assertTrue(done!!.isComplete)

        store.clearActive()
        assertNull(store.currentActive())
        val usage = store.currentUsage()
        assertEquals(1, usage.unlocks)
        assertFalse(usage.isLocked(store.currentSettings()))
        assertEquals(5 * minute, usage.remainingMs(store.currentSettings()))
        store.clearActive()
        assertEquals("clearing with nothing to answer doesn't unlock again", 1, store.currentUsage().unlocks)

        assertEquals("a new day starts from nothing", ReelsUsage(day = d + 1, watchedMs = minute), store.addWatched(today = d + 1, ms = minute))
        assertEquals("yesterday is kept for the dashboard", d, store.history.first().first().day)
    }

    @Test
    fun looserSettingsWaitForTomorrowStricterOnesApplyNow() = runBlocking {
        val d = LocalDate.now().toEpochDay()
        assertFalse("switching on applies at once", store.saveSettings(on, today = d))
        assertTrue("more free minutes wait for tomorrow", store.saveSettings(on.copy(graceMinutes = 30), today = d))
        assertEquals(10, store.currentSettings().graceMinutes)
        assertEquals(30, store.pending.first()!!.settings.graceMinutes)
        assertFalse("fewer free minutes apply at once", store.saveSettings(on.copy(graceMinutes = 5), today = d))
        assertEquals(5, store.currentSettings().graceMinutes)
        assertNull("and replace what was waiting", store.pending.first())
        assertTrue("switching off waits too", store.saveSettings(on.copy(graceMinutes = 5, enabled = false), today = d))
        assertTrue(store.currentSettings().enabled)
    }

    @Test
    fun eachUnlockAsksMoreAndFormatsRotate() {
        val s = on.copy(rules = ChallengeRules(requiredCorrect = 3), extraPerUnlock = 2)
        assertEquals(3, s.requiredFor(0))
        assertEquals(7, s.requiredFor(2))
        val formats = (0L until 21L).map { ReelsBudget.format(it, s) }.toSet()
        assertEquals(GateFormat.entries.toSet(), formats)
        assertEquals(GateFormat.PLAIN, ReelsBudget.format(10, s.copy(rotateFormats = false)))
        val locked = ReelsUsage(day = 1, unlocks = 1, lockedAt = 1_000)
        assertEquals(0, locked.cooldownLeftMs(s, 5_000))
        assertEquals(5 * minute - 4_000, locked.cooldownLeftMs(s.copy(cooldownMinutes = 5), 5_000))
    }
}
}
