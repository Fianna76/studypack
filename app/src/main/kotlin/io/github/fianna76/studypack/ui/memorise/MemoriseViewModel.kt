package io.github.fianna76.studypack.ui.memorise

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.data.settings.ReadingPreferences
import io.github.fianna76.studypack.quiz.Diagram
import io.github.fianna76.studypack.quiz.DiagramView
import io.github.fianna76.studypack.quiz.Diagrams
import io.github.fianna76.studypack.quiz.MemoriseFrame
import io.github.fianna76.studypack.quiz.MemoriseItem
import io.github.fianna76.studypack.quiz.MemoriseKind
import io.github.fianna76.studypack.quiz.MemorisePlan
import io.github.fianna76.studypack.quiz.MemoriseSettings
import io.github.fianna76.studypack.quiz.SessionBuilder
import io.github.fianna76.studypack.ui.navigation.QuizRoute
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/** An item to memorise, with the pack it came from. */
data class PackItem(val packId: String, val item: MemoriseItem) {
    val key: String get() = SessionBuilder.memoriseKey(packId, item.id)
}

data class KindChip(val kind: MemoriseKind, val count: Int)

enum class MemoriseStage { SETUP, PLAYING, DONE }

data class MemoriseUiState(
    val isLoading: Boolean = true,
    val title: String = "",
    val stage: MemoriseStage = MemoriseStage.SETUP,
    val kinds: List<KindChip> = emptyList(),
    val excludedKinds: Set<MemoriseKind> = emptySet(),
    val topics: List<Pair<String, String>> = emptyList(),
    val excludedTopics: Set<String> = emptySet(),
    val shuffle: Boolean = false,
    val settings: MemoriseSettings = MemoriseSettings(),
    /** The items the current choices play. */
    val selected: List<PackItem> = emptyList(),
    val frames: List<MemoriseFrame> = emptyList(),
    val frameIndex: Int = 0,
    val paused: Boolean = false,
    /** Items of the run (or selection) that have quiz questions. */
    val quizCount: Int = 0,
    /** Setup is open over a run that is still going: its choices change that run, and it carries on from the same item. */
    val runOnHold: Boolean = false,
    /** The item (from 1) and item count of the run on hold. */
    val heldAt: Pair<Int, Int> = 0 to 0,
) {
    val frame: MemoriseFrame? get() = frames.getOrNull(frameIndex)
    val canStart: Boolean get() = !isLoading && selected.isNotEmpty()
    val totalMs: Long get() = MemorisePlan.totalMs(MemorisePlan.frames(selected.map { it.item }, settings))

    /** Position of the current item in the run, from 1, and the run's item count. */
    val itemPosition: Pair<Int, Int>
        get() = (frame?.position?.plus(1) ?: 0) to selected.size
}

/** Where a run was left, so coming back carries on from the same item and showing. */
@Serializable
private data class MemoriseResume(
    val keys: List<String>,
    val position: Int,
    val repeat: Int,
    val excludedKinds: List<String> = emptyList(),
    val excludedTopics: List<String> = emptyList(),
    val shuffle: Boolean = false,
)

/**
 * The memorisation helper: plays a pack's `memorise` items as rapid cards (cue, then cue with answer, then a pause), each
 * shown a set number of times, then offers a quiz on just those items.
 */
class MemoriseViewModel(
    private val moduleCode: String,
    private val packId: String?,
    private val repository: StudyRepository,
    private val preferences: ReadingPreferences,
) : ViewModel() {

    private val _uiState = MutableStateFlow(MemoriseUiState())
    val uiState: StateFlow<MemoriseUiState> = _uiState.asStateFlow()

    private var all: List<PackItem> = emptyList()
    private var packIds: List<String> = emptyList()
    private var diagrams: Map<String, Map<String, Diagram>> = emptyMap()
    private var quizKeys: Set<String> = emptySet()
    private var playJob: Job? = null

    /** Whether the run playing was shuffled. */
    private var runShuffle = false

    /** The run put on hold while its setup is open: its items in order, and the item and showing it was on. */
    private var held: Pair<List<PackItem>, Pair<Int, Int>>? = null

    init {
        viewModelScope.launch {
            packIds = packId?.let(::listOf) ?: repository.packIdsInModule(moduleCode)
            all = repository.memoriseItems(packIds).map { (pack, item) -> PackItem(pack, item) }
            val content = repository.quizContent(packIds)
            diagrams = content.diagrams
            quizKeys = content.questions.mapNotNullTo(HashSet()) { q -> q.memoriseId?.let { SessionBuilder.memoriseKey(q.packId, it) } }
            val title = packId?.let { repository.pack(it)?.title } ?: moduleCode
            val usedTopics = all.mapTo(HashSet()) { it.item.topicId }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    title = title,
                    kinds = MemoriseKind.entries.mapNotNull { k -> all.count { p -> p.item.kind == k }.takeIf { n -> n > 0 }?.let { n -> KindChip(k, n) } },
                    topics = content.topics.filter { t -> t.id in usedTopics }.map { t -> t.id to t.name },
                    settings = preferences.memorise.first(),
                )
            }
            reselect()
            resume()
        }
    }

    private val resumeScope = "$moduleCode/${packId ?: "*"}"
    private var savedAt: Pair<Int, Int>? = null

    /** Picks up a run left part-way, paused on the item and showing it was on. */
    private suspend fun resume() {
        val saved = preferences.memoriseResume(resumeScope)
            ?.let { runCatching { Json.decodeFromString(MemoriseResume.serializer(), it) }.getOrNull() } ?: return
        // A run started (or put on hold) while the saved one was being read wins over it.
        if (_uiState.value.frames.isNotEmpty()) return
        val byKey = all.associateBy { it.key }
        val items = saved.keys.mapNotNull(byKey::get)
        if (items.size != saved.keys.size || items.isEmpty()) return preferences.setMemoriseResume(resumeScope, null)
        val frames = MemorisePlan.frames(items.map { it.item }, _uiState.value.settings)
        val index = MemorisePlan.frameOfItem(frames, saved.position.coerceIn(items.indices), saved.repeat) ?: 0
        savedAt = frames[index].position to frames[index].repeat
        runShuffle = saved.shuffle
        _uiState.update {
            it.copy(stage = MemoriseStage.PLAYING, selected = items, frames = frames, frameIndex = index, paused = true,
                quizCount = items.count { p -> p.key in quizKeys },
                excludedKinds = saved.excludedKinds.mapNotNullTo(HashSet()) { k -> MemoriseKind.of(k) },
                excludedTopics = saved.excludedTopics.toSet(),
                shuffle = saved.shuffle)
        }
    }

    /** Remembers the item and showing on screen (only when they change). */
    private fun saveProgress() {
        val state = _uiState.value
        val frame = state.frame ?: return
        val at = frame.position to frame.repeat
        if (state.stage != MemoriseStage.PLAYING || at == savedAt) return
        savedAt = at
        val value = Json.encodeToString(
            MemoriseResume.serializer(),
            MemoriseResume(
                keys = state.selected.map { it.key },
                position = at.first,
                repeat = at.second,
                excludedKinds = state.excludedKinds.map { it.wire },
                excludedTopics = state.excludedTopics.toList(),
                shuffle = runShuffle,
            ),
        )
        viewModelScope.launch { preferences.setMemoriseResume(resumeScope, value) }
    }

    private fun clearProgress() {
        savedAt = null
        viewModelScope.launch { preferences.setMemoriseResume(resumeScope, null) }
    }

    /** A diagram view ready to draw, or `null`. */
    fun diagram(packId: String, view: DiagramView?): Diagram? {
        view ?: return null
        val diagram = diagrams[packId]?.get(view.diagram) ?: return null
        return Diagrams.apply(diagram, view)
    }

    fun toggleKind(kind: MemoriseKind) {
        _uiState.update { it.copy(excludedKinds = if (kind in it.excludedKinds) it.excludedKinds - kind else it.excludedKinds + kind) }
        reselect()
    }

    fun toggleTopic(id: String) {
        _uiState.update { it.copy(excludedTopics = if (id in it.excludedTopics) it.excludedTopics - id else it.excludedTopics + id) }
        reselect()
    }

    fun setShuffle(on: Boolean) {
        _uiState.update { it.copy(shuffle = on) }
        reselect()
    }

    fun updateSettings(change: (MemoriseSettings) -> MemoriseSettings) {
        val settings = change(_uiState.value.settings).let {
            it.copy(
                cueMs = it.cueMs.coerceIn(MemoriseSettings.CUE_RANGE),
                revealMs = it.revealMs.coerceIn(MemoriseSettings.REVEAL_RANGE),
                pauseMs = it.pauseMs.coerceIn(MemoriseSettings.PAUSE_RANGE),
                repeats = it.repeats.coerceIn(MemoriseSettings.REPEAT_RANGE),
            )
        }
        _uiState.update { it.copy(settings = settings) }
        viewModelScope.launch { preferences.setMemorise(settings) }
    }

    private fun reselect() {
        val state = _uiState.value
        val chosen = all.filter { it.item.kind !in state.excludedKinds && it.item.topicId !in state.excludedTopics }
        val ordered = if (state.shuffle) chosen.shuffled(Random(System.nanoTime())) else chosen
        _uiState.update { it.copy(selected = ordered, quizCount = ordered.count { p -> p.key in quizKeys }) }
    }

    fun start() {
        val state = _uiState.value
        if (!state.canStart) return
        val byItem = state.selected.associateBy { it.item }
        val frames = MemorisePlan.frames(byItem.keys.toList(), state.settings)
        held = null
        runShuffle = state.shuffle
        savedAt = null
        _uiState.update { it.copy(stage = MemoriseStage.PLAYING, frames = frames, frameIndex = 0, paused = false, runOnHold = false) }
        saveProgress()
        play()
    }

    /** Pauses the run and opens its setup, so the choices and timing can change without losing the place. */
    fun openSettings() {
        val state = _uiState.value
        val frame = state.frame ?: return
        if (state.stage != MemoriseStage.PLAYING) return
        playJob?.cancel()
        held = state.selected to (frame.position to frame.repeat)
        _uiState.update {
            it.copy(stage = MemoriseStage.SETUP, paused = true, runOnHold = true, heldAt = frame.position + 1 to state.selected.size)
        }
        reselect()
    }

    /**
     * Back to the run on hold with the choices now in setup: dropped items leave it, newly chosen ones join the end,
     * new timing applies, and it carries on from the same item (or the next one still chosen).
     */
    fun resumeRun(playNow: Boolean = true) {
        val (run, at) = held ?: return start()
        val state = _uiState.value
        val pack = all.withIndex().associate { (i, p) -> p.key to i }
        val rest: (List<PackItem>) -> List<PackItem> = when {
            state.shuffle == runShuffle -> { items -> items }
            state.shuffle -> { items -> items.shuffled(Random(System.nanoTime())) }
            else -> { items -> items.sortedBy { pack[it.key] ?: Int.MAX_VALUE } }
        }
        val next = MemorisePlan.rearrange(run, at.first, state.selected, rest) ?: return
        val frames = MemorisePlan.frames(next.order.map { it.item }, state.settings)
        val sameItem = next.order[next.position] == run.getOrNull(at.first)
        val repeat = if (sameItem || state.settings.cycle) at.second.coerceIn(1, state.settings.repeats) else 1
        val index = MemorisePlan.frameOfItem(frames, next.position, repeat) ?: 0
        held = null
        runShuffle = state.shuffle
        savedAt = null
        _uiState.update {
            it.copy(
                stage = MemoriseStage.PLAYING, selected = next.order, frames = frames, frameIndex = index, paused = !playNow,
                runOnHold = false, quizCount = next.order.count { p -> p.key in quizKeys },
            )
        }
        saveProgress()
        if (playNow) play()
    }

    /** The pack of the item on screen. */
    fun packOf(item: MemoriseItem): String = _uiState.value.selected.firstOrNull { it.item == item }?.packId ?: packIds.firstOrNull().orEmpty()

    private fun play() {
        playJob?.cancel()
        playJob = viewModelScope.launch {
            while (true) {
                val state = _uiState.value
                val frame = state.frame ?: break
                delay(frame.durationMs)
                if (state.frameIndex + 1 >= state.frames.size) {
                    finish()
                    break
                }
                _uiState.update { it.copy(frameIndex = it.frameIndex + 1) }
                saveProgress()
            }
        }
    }

    fun togglePause() {
        val paused = !_uiState.value.paused
        _uiState.update { it.copy(paused = paused) }
        if (paused) playJob?.cancel() else play()
    }

    /** On to the next item (skipping this one's remaining showings). */
    fun next() = jump { frames, index -> MemorisePlan.nextItem(frames, index) }

    /** Back to where this item's showings began, or to the item before if already there. */
    fun previous() = jump { frames, index -> MemorisePlan.previousItem(frames, index) }

    /** Straight to item [number] (from 1): its first showing, or this round's when the set cycles. */
    fun goToItem(number: Int) = jump { frames, index ->
        val repeat = if (_uiState.value.settings.cycle) frames[index].repeat else 1
        MemorisePlan.frameOfItem(frames, (number - 1).coerceIn(0, _uiState.value.selected.size - 1), repeat)
    }

    /** Shuffles the items after the one on screen, keeping where you are. */
    fun shuffleRest() {
        val state = _uiState.value
        val frame = state.frame ?: return
        if (state.stage != MemoriseStage.PLAYING) return
        val here = frame.position
        val order = state.selected.take(here + 1) + state.selected.drop(here + 1).shuffled(Random(System.nanoTime()))
        val frames = MemorisePlan.frames(order.map { it.item }, state.settings)
        val index = MemorisePlan.frameOfItem(frames, here, frame.repeat) ?: 0
        savedAt = null
        _uiState.update { it.copy(selected = order, frames = frames, frameIndex = index) }
        saveProgress()
        if (!state.paused) play()
    }

    private fun jump(target: (List<MemoriseFrame>, Int) -> Int?) {
        val state = _uiState.value
        if (state.stage != MemoriseStage.PLAYING) return
        val to = target(state.frames, state.frameIndex)
        if (to == null) {
            playJob?.cancel()
            finish()
            return
        }
        _uiState.update { it.copy(frameIndex = to) }
        saveProgress()
        if (!state.paused) play()
    }

    private fun finish() {
        clearProgress()
        _uiState.update { it.copy(stage = MemoriseStage.DONE) }
    }

    fun stop() {
        playJob?.cancel()
        held = null
        _uiState.update { it.copy(runOnHold = false) }
        finish()
    }

    fun backToSetup() {
        playJob?.cancel()
        clearProgress()
        held = null
        _uiState.update { it.copy(stage = MemoriseStage.SETUP, frames = emptyList(), frameIndex = 0, paused = false, runOnHold = false) }
        reselect()
    }

    /** The quiz on the items just played (or chosen), or `null` if none of them has questions. */
    fun quizRoute(): QuizRoute? {
        val keys = _uiState.value.selected.map { it.key }.filter { it in quizKeys }
        if (keys.isEmpty()) return null
        return QuizRoute(
            moduleCode = moduleCode,
            packIds = packIds,
            length = MODE_MEMORISE,
            examMode = false,
            seed = Random.nextLong(),
            memoriseKeys = keys,
        )
    }

    companion object {
        /** Saved as the session's mode, so results show it was a memorisation quiz. */
        const val MODE_MEMORISE = "MEMORISE"

        fun factory(moduleCode: String, packId: String?): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                MemoriseViewModel(moduleCode, packId, container.repository, container.readingPreferences)
            }
        }
    }
}
