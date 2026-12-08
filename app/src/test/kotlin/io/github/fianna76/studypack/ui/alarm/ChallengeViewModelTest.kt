package io.github.fianna76.studypack.ui.alarm

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.fianna76.studypack.alarm.ActiveAlarm
import io.github.fianna76.studypack.alarm.AlarmSource
import io.github.fianna76.studypack.alarm.AlarmStore
import io.github.fianna76.studypack.alarm.ChallengeProgress
import io.github.fianna76.studypack.alarm.ChallengeRules
import io.github.fianna76.studypack.quiz.PackParser
import io.github.fianna76.studypack.testing.MainDispatcherRule
import io.github.fianna76.studypack.testing.TestGraph
import io.github.fianna76.studypack.testing.resource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChallengeViewModelTest {

    @get:Rule(order = 0)
    val tmp = TemporaryFolder()

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    private val graph by lazy { TestGraph(tmp.newFolder("app")) }
    private val store by lazy {
        AlarmStore(PreferenceDataStoreFactory.create(scope = graph.scope) { File(tmp.root, "alarms.preferences_pb") })
    }

    private val packId = "ee5105-ecg-amp"

    @After
    fun tearDown() = graph.close()

    private fun importPack() = runBlocking {
        graph.repository.savePack(checkNotNull(PackParser.parse(resource("EE5105-ecg-amp.studypack.json")).pack))
    }

    private fun ring(rules: ChallengeRules, seed: Long = 5) = runBlocking {
        store.startRinging(ActiveAlarm(AlarmSource.Quiz(1), "Exam day", rules, startedAt = 0, seed = seed))
    }

    private fun ChallengeViewModel.await(predicate: (ChallengeUiState) -> Boolean): ChallengeUiState =
        runBlocking { withTimeout(10_000) { uiState.first(predicate) } }

    private fun ChallengeViewModel.question(): ChallengeUiState = await { !it.loading && it.question != null && !it.answered }

    /** Answers the question showing, right or wrong, and waits for the answer to be saved. */
    private fun ChallengeViewModel.answer(right: Boolean): ChallengeUiState {
        val state = question()
        val q = state.question!!
        choose(if (right) q.correctIndex else (q.correctIndex + 1) % 4)
        val total = state.progress.correct + state.progress.wrong + 1
        return await { it.answered && it.progress.correct + it.progress.wrong == total }
    }

    @Test
    fun theAlarmStopsAfterEnoughRightAnswers() {
        importPack()
        ring(ChallengeRules(listOf(packId), requiredCorrect = 2))
        val vm = ChallengeViewModel(store, graph.repository)
        assertEquals("Exam day", vm.question().label)

        // Wrong answers alone never turn it off.
        repeat(3) {
            val state = vm.answer(right = false)
            assertFalse(state.finished)
            assertFalse(state.answeredRight)
            vm.next()
        }
        val first = vm.answer(right = true)
        assertFalse(first.finished)
        assertEquals(ChallengeProgress(correct = 1, wrong = 3), runBlocking { store.currentActive()!!.progress })
        vm.next()

        val done = vm.answer(right = true)
        assertTrue(done.finished)
        assertFalse(done.endedByWrong)
        assertNull("the ringing service stops when this clears", runBlocking { store.currentActive() })

        // Answers count towards the questions' history like a tutor-mode quiz.
        val history = runBlocking { graph.repository.history(listOf(packId)) }
        assertEquals(5, history.values.sumOf { it.seen })
        assertEquals(3, history.values.sumOf { it.wrong })
    }

    @Test
    fun aWrongAnswerLimitAlsoStopsIt() {
        importPack()
        ring(ChallengeRules(emptyList(), requiredCorrect = 10, maxWrong = 2))
        val vm = ChallengeViewModel(store, graph.repository)
        vm.answer(right = true)
        vm.next()
        vm.answer(right = false)
        vm.next()
        val done = vm.answer(right = false)
        assertTrue(done.finished)
        assertTrue(done.endedByWrong)
        assertNull(runBlocking { store.currentActive() })
    }

    @Test
    fun aRestartCarriesOnWithTheSameQuestions() {
        importPack()
        ring(ChallengeRules(listOf(packId), requiredCorrect = 3), seed = 99)
        val first = ChallengeViewModel(store, graph.repository)
        val asked = first.question().question!!.question.key
        first.answer(right = true)
        first.next()
        val second = first.question().question!!.question.key
        assertNotEquals(asked, second)

        // The screen (or the whole app) is recreated: the answer so far is kept, and the same next question comes.
        val restarted = ChallengeViewModel(store, graph.repository)
        val state = restarted.question()
        assertEquals(second, state.question!!.question.key)
        assertEquals(ChallengeProgress(correct = 1), state.progress)
    }

    @Test
    fun deletedPacksFallBackToTheWholeLibrary() {
        importPack()
        ring(ChallengeRules(listOf("deleted-pack"), requiredCorrect = 1))
        val vm = ChallengeViewModel(store, graph.repository)
        assertEquals(packId, vm.question().question!!.question.packId)
    }

    @Test
    fun withNoQuestionsAtAllItCanBeTurnedOff() {
        ring(ChallengeRules(requiredCorrect = 3))
        val vm = ChallengeViewModel(store, graph.repository)
        assertTrue(vm.await { !it.loading }.noQuestions)
        vm.turnOffWithoutQuestions()
        assertTrue(vm.await { it.finished }.finished)
        assertNull(runBlocking { store.currentActive() })
    }

    @Test
    fun nothingRinging() {
        // No waiting: the test dispatcher's clock is virtual (the 3 s wait is covered by the test below).
        val vm = ChallengeViewModel(store, graph.repository, startWaitMs = 0)
        assertTrue(vm.await { !it.loading }.notRinging)
    }

    @Test
    fun anAlarmStartingAfterNotRingingWasShownStillShowsUp() {
        importPack()
        // An alarm can take a few seconds to start (Android holds exact alarms back about 5 s).
        val vm = ChallengeViewModel(store, graph.repository, startWaitMs = 0)
        assertTrue(vm.await { !it.loading }.notRinging)
        ring(ChallengeRules(requiredCorrect = 1))
        assertEquals("Exam day", vm.question().label)
    }

    @Test
    fun anAlarmStartingJustAfterTheScreenOpensIsPickedUp() {
        importPack()
        // "Try it now" opens the screen before the alarm (started through an exact alarm) is saved.
        val vm = ChallengeViewModel(store, graph.repository)
        ring(ChallengeRules(requiredCorrect = 1))
        assertEquals("Exam day", vm.question().label)
    }
}
