package io.github.fianna76.studypack.ui.setup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.fianna76.studypack.data.settings.QuizFilterPreferences
import io.github.fianna76.studypack.data.settings.QuizFilterStore
import io.github.fianna76.studypack.quiz.PackParser
import io.github.fianna76.studypack.quiz.QuizLength
import io.github.fianna76.studypack.testing.MainDispatcherRule
import io.github.fianna76.studypack.testing.TestGraph
import io.github.fianna76.studypack.testing.resource
import io.github.fianna76.studypack.ui.navigation.GameRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/** Quiz setup keeps its topic filters and slider between visits (a cancelled quiz, the app closed). */
@RunWith(AndroidJUnit4::class)
class SetupViewModelTest {

    @get:Rule(order = 0)
    val tmp = TemporaryFolder()

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    private val graph by lazy { TestGraph(tmp.newFolder("app")) }
    private val packId = "ee5105-ecg-amp"
    private val prefsFile by lazy { File(tmp.root, "quiz_filters.preferences_pb") }
    private val filters by lazy { QuizFilterPreferences(PreferenceDataStoreFactory.create { prefsFile }) }

    @Before
    fun setUp() = runBlocking {
        graph.repository.savePack(checkNotNull(PackParser.parse(resource("EE5105-ecg-amp.studypack.json")).pack))
    }

    @After
    fun tearDown() = graph.close()

    private fun viewModel(queue: (GameRoute) -> Unit = {}) =
        SetupViewModel("EE5105", packId, graph.repository, filters = filters, queueGame = queue)

    private fun SetupViewModel.loaded(): SetupUiState = awaitState { true }

    /** The first loaded state that matches (the state updates as the screen's flows run). */
    private fun SetupViewModel.awaitState(predicate: (SetupUiState) -> Boolean): SetupUiState =
        runBlocking { withTimeout(10_000) { uiState.first { !it.isLoading && predicate(it) } } }

    private fun awaitSaved(predicate: (io.github.fianna76.studypack.data.settings.SavedFilters?) -> Boolean) = runBlocking {
        withTimeout(10_000) {
            val scope = QuizFilterStore.scope("EE5105", packId)
            while (!predicate(filters.load(scope))) delay(20)
        }
    }

    @Test
    fun topicsSwitchedOffStayOffNextTime() {
        val first = viewModel()
        val state = first.loaded()
        assertTrue(state.allTopicsSelected)
        assertFalse(state.hasFilters)
        val off = state.topics.first().id
        first.toggleTopic(off)
        first.setCount(7)
        first.saveCount()
        awaitSaved { it?.excludedTopics == setOf(off) && it.questionCount == 7 }

        // A new visit (the quiz was cancelled, or the app closed): the same filters and slider.
        val again = viewModel().awaitState { !it.allTopicsSelected }
        assertEquals(state.topics.map { it.id }.toSet() - off, again.selectedTopics)
        assertTrue(again.hasFilters)
        assertEquals(7, again.count)
        assertEquals(QuizLength.MIXED, again.length)
    }

    @Test
    fun clearFiltersSwitchesEverythingBackOn() {
        val vm = viewModel()
        val state = vm.loaded()
        vm.deselectAllTopics()
        assertFalse(vm.awaitState { it.selectedTopics.isEmpty() }.canStart)
        vm.toggleTopic(state.topics[1].id)
        vm.awaitState { it.selectedTopics == setOf(state.topics[1].id) }
        vm.clearFilters()
        assertFalse(vm.awaitState { it.allTopicsSelected }.hasFilters)
        awaitSaved { it == null || it.excludedTopics.isEmpty() }
        assertTrue(viewModel().loaded().allTopicsSelected)
    }

    @Test
    fun theNextQuizOfAGameGoesToItsLobby() {
        val queued = ArrayList<GameRoute>()
        val vm = viewModel { queued += it }
        vm.loaded()
        vm.setCount(5)
        vm.awaitState { it.count == 5 }
        assertTrue(vm.queueForGame())
        assertEquals(1, queued.size)
        assertEquals(5, queued.single().count)
        assertEquals(listOf(packId), queued.single().packIds)
    }
}
