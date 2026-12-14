package io.github.fianna76.studypack.ui.memorise

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.fianna76.studypack.data.settings.ReadingPreferences
import io.github.fianna76.studypack.testing.MainDispatcherRule
import io.github.fianna76.studypack.testing.TestGraph
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MemoriseViewModelTest {

    @get:Rule(order = 0)
    val tmp = TemporaryFolder()

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    private val graph by lazy { TestGraph(tmp.newFolder("app")) }
    private val preferences by lazy { ReadingPreferences(PreferenceDataStoreFactory.create { File(tmp.root, "settings.preferences_pb") }) }

    @Before
    fun setUp() {
        graph.importer.importSample()
        graph.awaitReports()
    }

    @After
    fun tearDown() = graph.close()

    private fun viewModel() = MemoriseViewModel("DEMO101", null, graph.repository, preferences)

    private fun MemoriseViewModel.await(test: (MemoriseUiState) -> Boolean) =
        runBlocking { withTimeout(20_000) { uiState.first(test) } }

    @Test
    fun skipsByItemJumpsAndResumesWhereItWasLeft() {
        val vm = viewModel()
        vm.await { !it.isLoading && it.selected.isNotEmpty() }
        vm.updateSettings { it.copy(repeats = 3, cycle = false) }
        vm.start()
        vm.togglePause()
        val count = vm.uiState.value.selected.size
        assertEquals(1 to count, vm.uiState.value.itemPosition)

        vm.next() // the next item, not the second showing of the first
        assertEquals(2, vm.uiState.value.itemPosition.first)
        assertEquals(1, vm.uiState.value.frame!!.repeat)
        vm.goToItem(5)
        assertEquals(5, vm.uiState.value.itemPosition.first)
        vm.previous()
        assertEquals(4, vm.uiState.value.itemPosition.first)

        vm.shuffleRest()
        val order = vm.uiState.value.selected.map { it.key }
        assertEquals(4, vm.uiState.value.itemPosition.first)

        runBlocking {
            withTimeout(10_000) {
                // Both the move back and the shuffle save the place; wait for the shuffled order, not just the position.
                val saved = "\"keys\":[" + order.joinToString(",") { "\"$it\"" } + "],\"position\":3"
                while (preferences.memoriseResume("DEMO101/*")?.contains(saved) != true) delay(20)
            }
        }
        val again = viewModel()
        val resumed = again.await { it.stage == MemoriseStage.PLAYING }
        assertEquals(4, resumed.itemPosition.first)
        assertTrue(resumed.paused)
        assertEquals(order, resumed.selected.map { it.key })

        again.backToSetup()
        runBlocking { withTimeout(10_000) { while (preferences.memoriseResume("DEMO101/*") != null) delay(20) } }
    }

    @Test
    fun changesSettingsMidRunWithoutLosingThePlace() {
        val vm = viewModel()
        vm.await { !it.isLoading && it.selected.isNotEmpty() }
        vm.updateSettings { it.copy(repeats = 3, cycle = false) }
        vm.start()
        vm.togglePause()
        vm.goToItem(3)
        val here = vm.uiState.value.frame!!.item
        val other = vm.uiState.value.kinds.map { it.kind }.first { it != here.kind }

        vm.openSettings()
        val setup = vm.uiState.value
        assertEquals(MemoriseStage.SETUP, setup.stage)
        assertTrue(setup.runOnHold)
        assertEquals(3, setup.heldAt.first)
        vm.toggleKind(other)
        vm.updateSettings { it.copy(repeats = 2, cycle = true) }
        vm.resumeRun(playNow = false)

        val after = vm.uiState.value
        assertEquals(MemoriseStage.PLAYING, after.stage)
        assertTrue(after.paused)
        assertEquals(here, after.frame!!.item)
        assertTrue(after.selected.none { it.item.kind == other })
        assertEquals(2, after.settings.repeats)
        assertTrue(after.frames.all { it.repeat <= 2 })
        assertTrue(other in after.excludedKinds)

        // The changed choices are kept with the run when coming back.
        runBlocking {
            withTimeout(10_000) {
                while (preferences.memoriseResume("DEMO101/*")?.contains("\"excludedKinds\":[\"${other.wire}\"]") != true) delay(20)
            }
        }
        val again = viewModel()
        val resumed = again.await { it.stage == MemoriseStage.PLAYING }
        assertEquals(here, resumed.frame!!.item)
        assertTrue(other in resumed.excludedKinds)
        again.stop()
    }
}
