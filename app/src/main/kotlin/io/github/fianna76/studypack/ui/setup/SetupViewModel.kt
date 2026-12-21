package io.github.fianna76.studypack.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.data.QuizContent
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.data.settings.QuizFilterStore
import io.github.fianna76.studypack.data.settings.QuizOptions
import io.github.fianna76.studypack.data.settings.QuizOptionsStore
import io.github.fianna76.studypack.data.settings.SavedFilters
import io.github.fianna76.studypack.quiz.QuestionHistory
import io.github.fianna76.studypack.quiz.QuestionKey
import io.github.fianna76.studypack.quiz.QuizCategory
import io.github.fianna76.studypack.quiz.QuizLength
import io.github.fianna76.studypack.quiz.Recall
import io.github.fianna76.studypack.quiz.SessionBuilder
import io.github.fianna76.studypack.ui.navigation.GameRoute
import io.github.fianna76.studypack.ui.navigation.QuizRoute
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.random.Random

data class TopicChip(val id: String, val name: String, val count: Int)

/** A kind of question the pack has, and how many (with the topic filters applied). */
data class CategoryChip(val category: QuizCategory, val count: Int)

/** A quiz length on the setup screen. [count] is how many questions it would ask, where that varies. */
data class LengthOption(val length: QuizLength, val enabled: Boolean, val count: Int? = null, val max: Int? = null)

data class SetupUiState(
    val isLoading: Boolean = true,
    /** The pack's title when quizzing one pack, otherwise `null` (all packs in the module). */
    val packTitle: String? = null,
    val lengths: List<LengthOption> = emptyList(),
    val length: QuizLength = QuizLength.MIXED,
    /** The number of questions on the slider ([QuizLength.MIXED]), 1 to [maxCount]. */
    val count: Int = 0,
    /** Every question the filters leave (variant groups count once): the slider's end. */
    val maxCount: Int = 0,
    val topics: List<TopicChip> = emptyList(),
    val selectedTopics: Set<String> = emptySet(),
    val demoAskedAvailable: Boolean = false,
    val demoAskedOnly: Boolean = false,
    /** Kinds of question the pack has: memorisation, calculation, diagram. */
    val categories: List<CategoryChip> = emptyList(),
    /** Kinds switched off. */
    val excludedCategories: Set<QuizCategory> = emptySet(),
    val examMode: Boolean = false,
    val weakSpotsAvailable: Boolean = false,
    /** Questions the session would have. */
    val sessionSize: Int = 0,
    /** Topics those questions come from. */
    val sessionTopics: Int = 0,
    /** How questions are asked (for every quiz). */
    val options: QuizOptions = QuizOptions(),
) {
    val allTopicsSelected: Boolean get() = topics.isNotEmpty() && selectedTopics.size == topics.size

    /** A topic or kind of question is switched off, or "Demo-asked only" is on: "Clear filters" has something to clear. */
    val hasFilters: Boolean get() = !allTopicsSelected || demoAskedOnly || excludedCategories.isNotEmpty()
    val canStart: Boolean get() = !isLoading && sessionSize > 0
}

private data class Choices(
    val length: QuizLength = QuizLength.MIXED,
    /** The slider's number of questions; `null` for the default ([DEFAULT_COUNT], or all if fewer). */
    val count: Int? = null,
    /** `null` until content loads, then every topic. */
    val topics: Set<String>? = null,
    val demoAskedOnly: Boolean = false,
    val excludedCategories: Set<QuizCategory> = emptySet(),
    val examMode: Boolean = false,
)

private data class Loaded(val packIds: List<String>, val packTitle: String?, val content: QuizContent)

@OptIn(ExperimentalCoroutinesApi::class)
class SetupViewModel(
    private val moduleCode: String,
    private val packId: String?,
    private val repository: StudyRepository,
    private val randomSeed: () -> Long = { Random.nextLong() },
    /** Keeps the topic filters between visits; `null` forgets them when the screen closes. */
    private val filters: QuizFilterStore? = null,
    /** Hands a quiz to the group game being hosted, for its lobby ("Play another quiz"). */
    private val queueGame: (GameRoute) -> Unit = {},
    /** How questions are asked; `null` uses the defaults and forgets changes. */
    private val optionsStore: QuizOptionsStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val options = MutableStateFlow(QuizOptions())

    private val filterScope = QuizFilterStore.scope(moduleCode, packId)

    private val loaded = MutableStateFlow<Loaded?>(null)
    private val choices = MutableStateFlow(Choices())

    private val history = loaded.flatMapLatest { content ->
        if (content == null) emptyFlow() else repository.observeHistory(content.packIds).onStart { emit(emptyMap()) }
    }

    val uiState: StateFlow<SetupUiState> = combine(loaded, choices, history.onStart { emit(emptyMap()) }, options) { loaded, choices, history, options ->
        if (loaded == null) SetupUiState() else state(loaded, choices, history).copy(options = options)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SetupUiState())

    init {
        optionsStore?.let { store -> viewModelScope.launch { options.value = store.current() } }
        viewModelScope.launch {
            val packIds = packId?.let(::listOf) ?: repository.packIdsInModule(moduleCode)
            val content = repository.quizContent(packIds)
            val title = packId?.let { repository.pack(it)?.title }
            val all = content.topics.map { t -> t.id }.toSet()
            val saved = filters?.load(filterScope)
            // The filters this setup last had, as long as they still leave a topic to ask about.
            val topics = saved?.let { all - it.excludedTopics }?.takeIf { it.isNotEmpty() } ?: all
            val categories = saved?.excludedCategories.orEmpty().mapNotNull(QuizCategory::of).toSet()
            choices.update {
                it.copy(topics = topics, demoAskedOnly = saved?.demoAskedOnly ?: false, count = saved?.questionCount, excludedCategories = categories)
            }
            loaded.value = Loaded(packIds, title, content)
        }
    }

    private fun state(loaded: Loaded, choices: Choices, history: Map<QuestionKey, QuestionHistory>): SetupUiState {
        val questions = loaded.content.questions
        val selected = choices.topics ?: emptySet()
        val demoAvailable = questions.any { it.isDemoAsked }
        val demoOnly = choices.demoAskedOnly && demoAvailable
        val present = QuizCategory.entries.filter { c -> questions.any { c.matches(it) } }
        val excluded = choices.excludedCategories.intersect(present.toSet())
        val pool = SessionBuilder.filterPool(questions, selected, demoOnly, excluded)
        val weakAvailable = SessionBuilder.hasWeakSpots(pool, history)
        val markedAvailable = SessionBuilder.hasMarkedForRevision(pool, history)
        val newAvailable = SessionBuilder.hasNotYetAnswered(pool, history)
        val now = clock()
        val dueCount = SessionBuilder.dueCount(pool, history, now)
        val maxCount = SessionBuilder.slotCount(pool)
        val count = (choices.count ?: DEFAULT_COUNT).coerceIn(minOf(1, maxCount), maxCount)
        // A mode whose questions the filters no longer include falls back to the slider.
        val length = when {
            choices.length == QuizLength.WEAK_SPOTS && !weakAvailable -> QuizLength.MIXED
            choices.length == QuizLength.MARKED_FOR_REVISION && !markedAvailable -> QuizLength.MIXED
            choices.length == QuizLength.NOT_YET_ANSWERED && !newAvailable -> QuizLength.MIXED
            choices.length == QuizLength.DUE && dueCount == 0 -> QuizLength.MIXED
            choices.length in SLIDER_LENGTHS -> QuizLength.MIXED
            else -> choices.length
        }
        val size = SessionBuilder.sessionSize(pool, length, history, count, now)
        val topicsInPool = pool.map { it.topicId }.toSet().size
        val sessionTopics = when (length) {
            QuizLength.EVERYTHING -> topicsInPool
            QuizLength.WEAK_SPOTS -> pool.filter { (history[it.key]?.wrong ?: 0) > 0 }.map { it.topicId }.toSet().size
            QuizLength.MARKED_FOR_REVISION -> pool.filter { history[it.key]?.isMarkedForRevision == true }.map { it.topicId }.toSet().size
            QuizLength.NOT_YET_ANSWERED -> pool.filter { history[it.key] == null }.map { it.topicId }.toSet().size
            QuizLength.DUE -> pool.filter { Recall.isDue(history[it.key], now) }.map { it.topicId }.toSet().size
            else -> minOf(topicsInPool, size)
        }
        val chipPool = SessionBuilder.filterPool(questions, null, demoOnly, excluded)
        val categoryPool = SessionBuilder.filterPool(questions, selected, demoOnly)
        return SetupUiState(
            isLoading = false,
            packTitle = loaded.packTitle,
            lengths = listOf(
                LengthOption(QuizLength.DUE, dueCount > 0, minOf(dueCount, SessionBuilder.DUE_LIMIT).takeIf { dueCount > 0 }),
                LengthOption(QuizLength.MIXED, enabled = maxCount > 0, count = count, max = maxCount),
                LengthOption(QuizLength.WEAK_SPOTS, weakAvailable, SessionBuilder.sessionSize(pool, QuizLength.WEAK_SPOTS, history).takeIf { weakAvailable }),
                LengthOption(
                    QuizLength.MARKED_FOR_REVISION,
                    markedAvailable,
                    SessionBuilder.sessionSize(pool, QuizLength.MARKED_FOR_REVISION, history).takeIf { markedAvailable },
                ),
                LengthOption(
                    QuizLength.NOT_YET_ANSWERED,
                    newAvailable,
                    SessionBuilder.sessionSize(pool, QuizLength.NOT_YET_ANSWERED, history).takeIf { newAvailable },
                ),
            ),
            length = length,
            count = count,
            maxCount = maxCount,
            topics = loaded.content.topics.map { topic ->
                TopicChip(topic.id, topic.name, SessionBuilder.slotCount(chipPool.filter { it.topicId == topic.id }))
            },
            selectedTopics = selected,
            demoAskedAvailable = demoAvailable,
            demoAskedOnly = demoOnly,
            categories = present.map { c -> CategoryChip(c, SessionBuilder.slotCount(categoryPool.filter { c.matches(it) })) },
            excludedCategories = excluded,
            examMode = choices.examMode,
            weakSpotsAvailable = weakAvailable,
            sessionSize = size,
            sessionTopics = sessionTopics,
        )
    }

    fun selectLength(length: QuizLength) = choices.update { it.copy(length = length) }

    /** Moves the slider: [count] questions, spread across the chosen topics. */
    fun setCount(count: Int) {
        val max = uiState.value.maxCount
        choices.update { it.copy(length = QuizLength.MIXED, count = count.coerceIn(minOf(1, max), max)) }
    }

    /** The slider was let go: keeps its number for next time. */
    fun saveCount() = persist(choices.value)

    fun toggleTopic(id: String) = changeFilters {
        val current = it.topics.orEmpty()
        it.copy(topics = if (id in current) current - id else current + id)
    }

    fun selectAllTopics() {
        val all = allTopics() ?: return
        changeFilters { it.copy(topics = all) }
    }

    /** Switches every topic off, to pick one or two. */
    fun deselectAllTopics() {
        if (allTopics() == null) return
        changeFilters { it.copy(topics = emptySet()) }
    }

    /** Every topic and kind on and "Demo-asked only" off: no filters at all. */
    fun clearFilters() {
        val all = allTopics() ?: return
        changeFilters { it.copy(topics = all, demoAskedOnly = false, excludedCategories = emptySet()) }
    }

    fun setDemoAskedOnly(on: Boolean) = changeFilters { it.copy(demoAskedOnly = on) }

    /** Switches a kind of question (memorisation, calculation, diagram) in or out of the quiz. */
    fun toggleCategory(category: QuizCategory) = changeFilters {
        it.copy(excludedCategories = if (category in it.excludedCategories) it.excludedCategories - category else it.excludedCategories + category)
    }

    private fun allTopics(): Set<String>? = loaded.value?.content?.topics?.map { it.id }?.toSet()

    /** Changes the filters and saves them at once, so they are kept whether or not a quiz starts. */
    private fun changeFilters(change: (Choices) -> Choices) = persist(choices.updateAndGet(change))

    private fun persist(choices: Choices) {
        val all = allTopics() ?: return
        val store = filters ?: return
        val saved = SavedFilters(
            excludedTopics = all - choices.topics.orEmpty(),
            demoAskedOnly = choices.demoAskedOnly,
            questionCount = choices.count,
            excludedCategories = choices.excludedCategories.mapTo(HashSet()) { it.name },
        )
        viewModelScope.launch { store.save(filterScope, saved) }
    }

    fun setExamMode(on: Boolean) = choices.update { it.copy(examMode = on) }

    /** Changes how questions are asked, for this and every later quiz. */
    fun setOptions(change: (QuizOptions) -> QuizOptions) {
        val updated = options.updateAndGet(change)
        optionsStore?.let { store -> viewModelScope.launch { store.save(updated) } }
    }

    /** The quiz to start with the current choices, or `null` if nothing would be asked. */
    fun quizRoute(): QuizRoute? {
        val state = uiState.value
        val loaded = loaded.value ?: return null
        if (!state.canStart) return null
        return QuizRoute(
            moduleCode = moduleCode,
            packIds = loaded.packIds,
            topicIds = if (state.allTopicsSelected) null else state.selectedTopics.toList(),
            demoAskedOnly = state.demoAskedOnly,
            length = state.length.name,
            count = state.count.takeIf { state.length == QuizLength.MIXED },
            examMode = state.examMode,
            seed = randomSeed(),
            excludedCategories = state.excludedCategories.map { it.name },
            recallFirst = state.options.recallFirst,
            askConfidence = state.options.askConfidence,
            relearn = state.options.relearn,
            mixTopics = state.options.mixTopics,
        )
    }

    /** A group game with the same questions a quiz with these settings would ask. */
    fun gameRoute(): GameRoute? {
        val state = uiState.value
        val loaded = loaded.value ?: return null
        if (!state.canStart) return null
        return GameRoute(
            title = state.packTitle ?: moduleCode,
            packIds = loaded.packIds,
            topicIds = if (state.allTopicsSelected) null else state.selectedTopics.toList(),
            demoAskedOnly = state.demoAskedOnly,
            // The game has no answer history: a due review plays as that many mixed questions.
            length = (if (state.length == QuizLength.DUE) QuizLength.MIXED else state.length).name,
            count = when (state.length) {
                QuizLength.MIXED -> state.count
                QuizLength.DUE -> state.sessionSize
                else -> null
            },
            seed = randomSeed(),
            excludedCategories = state.excludedCategories.map { it.name },
        )
    }

    /** Sends a quiz with these settings to the group game being hosted; `false` if nothing would be asked. */
    fun queueForGame(): Boolean {
        val route = gameRoute() ?: return false
        queueGame(route)
        return true
    }

    companion object {
        /** Where the slider starts: 20 questions, or all of them if there are fewer. */
        const val DEFAULT_COUNT = 20

        /** The old fixed lengths, now the slider. */
        private val SLIDER_LENGTHS = setOf(QuizLength.WARM_UP, QuizLength.BENCH_DEMO, QuizLength.FULL_MOCK, QuizLength.EVERYTHING)

        fun factory(moduleCode: String, packId: String?): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                SetupViewModel(
                    moduleCode,
                    packId,
                    container.repository,
                    filters = container.quizFilters,
                    queueGame = { container.nextGame.tryEmit(it) },
                    optionsStore = container.quizOptions,
                )
            }
        }
    }
}

