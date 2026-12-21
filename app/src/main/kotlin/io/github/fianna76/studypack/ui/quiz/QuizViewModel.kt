package io.github.fianna76.studypack.ui.quiz

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.data.QuizContent
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.quiz.Answers
import io.github.fianna76.studypack.quiz.Calibration
import io.github.fianna76.studypack.quiz.Confidence
import io.github.fianna76.studypack.quiz.QuestionKey
import io.github.fianna76.studypack.quiz.QuizCategory
import io.github.fianna76.studypack.quiz.QuizLength
import io.github.fianna76.studypack.quiz.QuizScore
import io.github.fianna76.studypack.quiz.ResolvedDiagrams
import io.github.fianna76.studypack.quiz.Scoring
import io.github.fianna76.studypack.quiz.SessionBuilder
import io.github.fianna76.studypack.quiz.SessionQuestion
import io.github.fianna76.studypack.ui.navigation.QuizRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

data class QuizUiState(
    val isLoading: Boolean = true,
    val failed: Boolean = false,
    val examMode: Boolean = false,
    val isRetry: Boolean = false,
    val questions: List<SessionQuestion> = emptyList(),
    /** Submitted answer (display index) per question, [Answers.SKIPPED] for "Don't know"; `null` while unanswered. */
    val answers: List<Int?> = emptyList(),
    val index: Int = 0,
    /** Exam mode: the option picked on the current question, changeable until Next. */
    val selection: Int? = null,
    val finished: Boolean = false,
    val topicNames: Map<String, String> = emptyMap(),
    val score: QuizScore? = null,
    /** Diagrams ready to draw, for the session's questions that have them. */
    val diagrams: Map<QuestionKey, ResolvedDiagrams> = emptyMap(),
    /** Recall first: the answers of the current question are hidden until "Show answers". */
    val recallFirst: Boolean = false,
    /** Whether the current question's answers have been shown (always, unless [recallFirst]). */
    val optionsShown: Boolean = true,
    /** Tutor mode asks how sure the user is before showing whether the answer was right. */
    val askConfidence: Boolean = false,
    /** Tutor mode with [askConfidence]: the option tapped, waiting for "Sure, unsure or guessing?". */
    val pending: Int? = null,
    /** The confidence given with each answer, where one was asked. */
    val confidences: List<Confidence?> = emptyList(),
    /** Indices of questions asked again because they were missed earlier in the session (relearning). */
    val repeats: Set<Int> = emptySet(),
) {
    val current: SessionQuestion? get() = questions.getOrNull(index)

    val currentDiagrams: ResolvedDiagrams? get() = current?.let { diagrams[it.question.key] }

    val currentAnswer: Int? get() = answers.getOrNull(index)

    /** Tutor mode shows the answer as soon as the question is answered (or skipped). */
    val isRevealed: Boolean get() = !examMode && currentAnswer != null

    /** "Don't know" is offered until the question is answered. */
    val canSkip: Boolean get() = !finished && current != null && currentAnswer == null

    val canGoNext: Boolean get() = if (examMode) selection != null else currentAnswer != null

    val isLast: Boolean get() = index == questions.lastIndex

    val answeredCount: Int get() = answers.count { it != null }

    val skippedCount: Int get() = answers.count { it == Answers.SKIPPED }

    val correctCount: Int get() = questions.indices.count { answers[it] != null && answers[it] == questions[it].correctIndex }

    /** Indices of questions answered wrong (not skipped), first tries only. */
    val missed: List<Int> get() = firstTries.filter {
        answers[it] != null && answers[it] != Answers.SKIPPED && answers[it] != questions[it].correctIndex
    }

    /** Indices of questions skipped with "Don't know": marked for revision (first tries only). */
    val skipped: List<Int> get() = firstTries.filter { answers[it] == Answers.SKIPPED }

    /** Indices of questions answered right (first tries only). */
    val right: List<Int> get() = firstTries.filter { answers[it] != null && answers[it] == questions[it].correctIndex }

    /** Indices of each question's first appearance: relearning repeats don't count towards the score. */
    val firstTries: List<Int> get() = questions.indices.filter { it !in repeats }

    /** The current question is a relearning repeat. */
    val isRepeat: Boolean get() = index in repeats

    /** The answers are on screen. */
    val showOptions: Boolean get() = optionsShown || currentAnswer != null

    /** How "sure", "unsure" and guessed answers in this session went. */
    val calibration: Calibration get() = Calibration.of(
        questions.indices.mapNotNull { i ->
            val c = confidences.getOrNull(i) ?: return@mapNotNull null
            val a = answers[i] ?: return@mapNotNull null
            c to (a == questions[i].correctIndex)
        },
    )
}

@Serializable
private data class SavedQuestion(val key: String, val order: List<Int>)

/** Everything needed to restore a session after rotation or process death. */
@Serializable
private data class SavedSession(
    val questions: List<SavedQuestion>,
    val answers: List<Int?>,
    val index: Int,
    val selection: Int? = null,
    val finished: Boolean = false,
    val startedAt: Long,
    val resultSaved: Boolean = false,
    val confidences: List<String?> = emptyList(),
    val repeats: List<Int> = emptyList(),
    val optionsShown: Boolean = true,
)

/**
 * Runs one quiz session: builds it from the route (seeded, so reproducible), records each answer
 * in the question history as it is given, and saves a summary when the session ends.
 *
 * Tutor mode locks an answer on tap and reveals the explanation; exam mode lets the answer change
 * until Next and reveals nothing until the results. Only answered questions reach the history.
 */
class QuizViewModel(
    private val route: QuizRoute,
    private val savedState: SavedStateHandle,
    private val repository: StudyRepository,
    /** Writes that must finish even if the screen is left straight away. */
    private val writeScope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val examMode = route.examMode && route.retryKeys.isEmpty()

    private val _uiState = MutableStateFlow(
        QuizUiState(
            examMode = examMode,
            isRetry = route.retryKeys.isNotEmpty(),
            recallFirst = route.recallFirst,
            optionsShown = !route.recallFirst,
            askConfidence = route.askConfidence && !examMode,
        ),
    )
    val uiState: StateFlow<QuizUiState> = _uiState.asStateFlow()

    private var startedAt = clock()
    private var resultSaved = false

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val content = repository.quizContent(route.packIds)
        val byKey = content.questions.associateBy { it.key }
        val saved = savedState.get<String>(KEY_SESSION)?.let { runCatching { json.decodeFromString(SavedSession.serializer(), it) }.getOrNull() }

        if (saved != null) {
            val questions = saved.questions.mapNotNull { q ->
                QuestionKey.decode(q.key)?.let(byKey::get)?.let { runCatching { SessionQuestion(it, q.order) }.getOrNull() }
            }
            if (questions.size != saved.questions.size) {
                _uiState.update { it.copy(isLoading = false, failed = true) }
                return
            }
            startedAt = saved.startedAt
            resultSaved = saved.resultSaved
            _uiState.update {
                it.copy(
                    isLoading = false,
                    questions = questions,
                    answers = saved.answers,
                    index = saved.index,
                    selection = saved.selection,
                    finished = saved.finished,
                    topicNames = content.topicNames,
                    diagrams = diagramsFor(questions, content),
                    confidences = List(questions.size) { i -> Confidence.of(saved.confidences.getOrNull(i)) },
                    repeats = saved.repeats.toSet(),
                    optionsShown = saved.optionsShown,
                ).let { s -> if (saved.finished) s.copy(score = score(s)) else s }
            }
            return
        }

        val random = Random(route.seed)
        val questions = if (route.retryKeys.isNotEmpty()) {
            SessionBuilder.buildRetry(route.retryKeys.mapNotNull { QuestionKey.decode(it)?.let(byKey::get) }, random)
        } else if (route.memoriseKeys.isNotEmpty()) {
            // The quiz after a memorisation run: only the items just played, one question per item direction.
            val pool = SessionBuilder.memorisationPool(content.questions, route.memoriseKeys.toSet())
            SessionBuilder.build(pool, QuizLength.EVERYTHING, emptyMap(), random)
        } else {
            val excluded = route.excludedCategories.mapNotNull(QuizCategory::of).toSet()
            val pool = SessionBuilder.filterPool(content.questions, route.topicIds?.toSet(), route.demoAskedOnly, excluded)
            val length = runCatching { QuizLength.valueOf(route.length) }.getOrDefault(QuizLength.BENCH_DEMO)
            // Weak spots and revision quizzes are chosen from the answer history.
            val needsHistory = length == QuizLength.WEAK_SPOTS || length == QuizLength.MARKED_FOR_REVISION || length == QuizLength.NOT_YET_ANSWERED
            val needs = needsHistory || length == QuizLength.DUE
            val history = if (needs) repository.history(route.packIds) else emptyMap()
            SessionBuilder.build(pool, length, history, random, route.count, now = clock(), mixTopics = route.mixTopics)
        }
        val built = _uiState.value.copy(
            isLoading = false,
            failed = questions.isEmpty(),
            questions = questions,
            answers = List(questions.size) { null },
            confidences = List(questions.size) { null },
            topicNames = content.topicNames,
            diagrams = diagramsFor(questions, content),
        )
        // Saved before it is shown, so a save can never overwrite an answer given meanwhile.
        save(built)
        _uiState.value = built
    }

    private fun diagramsFor(questions: List<SessionQuestion>, content: QuizContent): Map<QuestionKey, ResolvedDiagrams> =
        questions.mapNotNull { q -> content.diagramsFor(q.question)?.let { q.question.key to it } }.toMap()

    /**
     * Taps an option: locks it in tutor mode, selects it in exam mode. When tutor mode asks for confidence, the option
     * waits ([QuizUiState.pending]) for [confirm] and can still be changed.
     */
    fun choose(option: Int) {
        val state = _uiState.value
        val question = state.current ?: return
        if (state.finished || option !in question.options.indices || !state.showOptions) return
        if (state.examMode) {
            _uiState.update { it.copy(selection = option) }
        } else {
            if (state.currentAnswer != null) return
            if (state.askConfidence) {
                _uiState.update { it.copy(pending = option) }
                return
            }
            submit(option, null)
        }
        save()
    }

    /** Tutor mode: how sure the user was of the option waiting in [QuizUiState.pending]; locks it in. */
    fun confirm(confidence: Confidence) {
        val state = _uiState.value
        val option = state.pending ?: return
        if (state.finished || state.currentAnswer != null) return
        submit(option, confidence)
        save()
    }

    /** Recall first: shows the current question's answers. */
    fun showOptions() {
        if (_uiState.value.optionsShown) return
        _uiState.update { it.copy(optionsShown = true) }
        save()
    }

    fun next() {
        val state = _uiState.value
        if (state.finished || !state.canGoNext) return
        if (state.examMode) submit(state.selection ?: return, null)
        if (_uiState.value.isLast) {
            finish()
        } else {
            _uiState.update { it.copy(index = it.index + 1, selection = null, pending = null, optionsShown = !it.recallFirst) }
            save()
        }
    }

    /**
     * "Don't know": skips the current question and marks it for revision (not as wrong). Tutor
     * mode then shows the answer and explanation; exam mode moves straight on.
     */
    fun skip() {
        val state = _uiState.value
        val question = state.current ?: return
        if (!state.canSkip) return
        _uiState.update { it.copy(answers = it.answers.toMutableList().also { list -> list[it.index] = Answers.SKIPPED }, selection = null, pending = null) }
        writeScope.launch { repository.recordSkip(question.question.key) }
        if (state.examMode) {
            if (state.isLast) {
                finish()
                return
            }
            _uiState.update { it.copy(index = it.index + 1, optionsShown = !it.recallFirst) }
        } else {
            requeue(question)
        }
        save()
    }

    /** Ends the session now. An exam-mode pick that was not confirmed with Next does not count. */
    fun endEarly() {
        if (_uiState.value.finished) return
        finish()
    }

    /** A new tutor-mode session over the questions answered wrong, or `null` if none were. */
    fun retryRoute(): QuizRoute? = retry(_uiState.value.missed)

    /** A new tutor-mode session over the questions skipped with "Don't know", or `null` if none were. */
    fun retrySkippedRoute(): QuizRoute? = retry(_uiState.value.skipped)

    private fun retry(indices: List<Int>): QuizRoute? {
        val state = _uiState.value
        val keys = indices.map { state.questions[it].question.key.encode() }
        if (keys.isEmpty()) return null
        return route.copy(retryKeys = keys, examMode = false, length = MODE_RETRY, seed = Random.nextLong())
    }

    private fun submit(option: Int, confidence: Confidence?) {
        val state = _uiState.value
        val question = state.current ?: return
        val correct = option == question.correctIndex
        _uiState.update {
            it.copy(
                answers = it.answers.toMutableList().also { list -> list[it.index] = option },
                confidences = it.confidences.toMutableList().also { list -> list[it.index] = confidence },
                selection = null,
                pending = null,
            )
        }
        writeScope.launch { repository.recordAnswer(question.question.key, correct, tutorMode = !state.examMode, confidence = confidence) }
        if (!correct && !state.examMode) requeue(question)
    }

    /**
     * Relearning: a question missed in tutor mode comes back at the end of the session, with its answers in a new
     * order, until it is answered right once.
     */
    private fun requeue(question: SessionQuestion) {
        if (!route.relearn || _uiState.value.examMode) return
        val again = SessionBuilder.shuffleOptions(question.question, Random(route.seed + _uiState.value.questions.size))
        _uiState.update {
            it.copy(
                questions = it.questions + again,
                answers = it.answers + null,
                confidences = it.confidences + null,
                repeats = it.repeats + it.questions.size,
            )
        }
    }

    private fun score(state: QuizUiState): QuizScore {
        val first = state.firstTries
        return Scoring.score(first.map { state.questions[it] }, first.map { state.answers[it] }, state.topicNames)
    }

    private fun finish() {
        _uiState.update { it.copy(finished = true, selection = null, pending = null, score = score(it)) }
        val state = _uiState.value
        val score = state.score
        if (!resultSaved && score != null && score.answered > 0) {
            resultSaved = true
            val mode = if (state.isRetry) MODE_RETRY else route.length
            writeScope.launch {
                repository.saveSession(route.moduleCode, startedAt, mode, state.examMode, route.packIds, score, route.seed)
            }
        }
        save()
    }

    private fun save(state: QuizUiState = _uiState.value) {
        if (state.questions.isEmpty()) return
        val session = SavedSession(
            questions = state.questions.map { SavedQuestion(it.question.key.encode(), it.optionOrder) },
            answers = state.answers,
            index = state.index,
            selection = state.selection,
            finished = state.finished,
            startedAt = startedAt,
            resultSaved = resultSaved,
            confidences = state.confidences.map { it?.name },
            repeats = state.repeats.sorted(),
            optionsShown = state.optionsShown,
        )
        savedState[KEY_SESSION] = json.encodeToString(SavedSession.serializer(), session)
    }

    companion object {
        const val MODE_RETRY = "RETRY"
        private const val KEY_SESSION = "session"
        private val json = Json { ignoreUnknownKeys = true }

        fun factory(route: QuizRoute): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                QuizViewModel(route, createSavedStateHandle(), container.repository, container.applicationScope)
            }
        }
    }
}
