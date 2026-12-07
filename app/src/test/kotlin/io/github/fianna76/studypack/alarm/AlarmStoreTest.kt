package io.github.fianna76.studypack.alarm

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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

class AlarmStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val store by lazy {
        AlarmStore(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "alarms.preferences_pb") })
    }

    @After
    fun tearDown() = scope.cancel()

    private fun active(label: String = "Exam", rules: ChallengeRules = ChallengeRules(requiredCorrect = 2)) =
        ActiveAlarm(AlarmSource.Quiz(1), label, rules, startedAt = 1_000, seed = 7)

    @Test
    fun savingGivesNewAlarmsTheirOwnIds() = runBlocking {
        val first = store.save(QuizAlarm(0, 8, 0))
        val second = store.save(QuizAlarm(0, 6, 30, days = setOf(1, 2, 9), rules = ChallengeRules(requiredCorrect = 0)))
        assertEquals(1, first.id)
        assertEquals(2, second.id)
        assertEquals("invalid days are dropped", setOf(1, 2), second.days)
        assertEquals("rules are brought into range", 1, second.rules.requiredCorrect)
        // Earliest first.
        assertEquals(listOf(2, 1), store.currentAlarms().map { it.id })

        store.save(first.copy(label = "Lab"))
        assertEquals("Lab", store.alarm(1)?.label)
        assertEquals(2, store.currentAlarms().size)

        store.delete(1)
        assertEquals(listOf(2), store.currentAlarms().map { it.id })
        // IDs are never reused, so an old scheduled alarm can't ring for a new one.
        assertEquals(3, store.save(QuizAlarm(0, 9, 0)).id)
    }

    @Test
    fun switchingOnAndOff() = runBlocking {
        val alarm = store.save(QuizAlarm(0, 7, 0))
        store.setEnabled(alarm.id, false)
        assertFalse(store.alarm(alarm.id)!!.enabled)
        store.setEnabled(alarm.id, true)
        assertTrue(store.alarm(alarm.id)!!.enabled)
    }

    @Test
    fun newAlarmsUseTheRulesLastSaved() = runBlocking {
        store.saveGuard(GuardSettings(enabled = true, rules = ChallengeRules(requiredCorrect = 4)))
        assertEquals("the guard's, with no alarms yet", 4, store.defaultRules().requiredCorrect)
        store.save(QuizAlarm(0, 7, 0, rules = ChallengeRules(listOf("p"), requiredCorrect = 6, maxWrong = 3)))
        assertEquals(ChallengeRules(listOf("p"), 6, 3), store.defaultRules())
    }

    @Test
    fun aRingingAlarmKeepsItsAnswersWhenAnotherGoesOff() = runBlocking {
        assertEquals(active(), store.startRinging(active()))
        store.recordAnswer(right = true)
        val second = store.startRinging(active(label = "Other", rules = ChallengeRules(requiredCorrect = 9)))
        assertEquals("Exam", second.label)
        assertEquals(ChallengeProgress(correct = 1), second.progress)
        assertEquals(1, second.asked)
    }

    @Test
    fun answersAreSavedAsTheyAreGiven() = runBlocking {
        assertNull("nothing ringing", store.recordAnswer(right = true))
        store.startRinging(active())
        store.recordAnswer(right = false)
        val updated = store.recordAnswer(right = true)!!
        assertEquals(ChallengeProgress(correct = 1, wrong = 1), updated.progress)
        assertEquals(2, updated.asked)
        assertFalse(updated.isComplete)
        assertTrue(store.recordAnswer(right = true)!!.isComplete)

        // A finished alarm doesn't block the next one.
        val next = store.startRinging(active(label = "Tomorrow"))
        assertEquals("Tomorrow", next.label)
        store.clearActive()
        assertNull(store.currentActive())
    }

    @Test
    fun everyKindOfSourceSurvivesARestart() = runBlocking {
        val sources = listOf(AlarmSource.Quiz(3), AlarmSource.System("com.google.android.deskclock", "Clock", "0|key"), AlarmSource.Test(null), AlarmSource.Test(2))
        for (source in sources) {
            store.clearActive()
            store.startRinging(active().copy(source = source))
            assertEquals(source, store.currentActive()?.source)
            assertEquals(source, AlarmReceiver.decode(AlarmReceiver.encode(source)))
        }
        assertNull(AlarmReceiver.decode("not json"))
    }

    @Test
    fun soundsAreKept() = runBlocking {
        val song = AlarmSound("content://media/external/audio/media/42", "Morning song")
        val alarm = store.save(QuizAlarm(0, 7, 0, sound = song))
        assertEquals(song, store.alarm(alarm.id)?.sound)
        assertNull("the phone's default sound", store.save(QuizAlarm(0, 8, 0)).let { store.alarm(it.id)?.sound })

        val chime = AlarmSound("content://media/internal/audio/media/7", "Chime")
        store.saveGuard(GuardSettings(enabled = true, keepOtherAppSound = false, sound = chime))
        assertEquals(GuardSettings(enabled = true, keepOtherAppSound = false, sound = chime), store.currentGuard())

        store.startRinging(active().copy(sound = song))
        assertEquals(song, store.currentActive()?.sound)
    }
}
