package io.github.fianna76.studypack.ui.alarm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.alarm.ActiveAlarm
import io.github.fianna76.studypack.alarm.ChallengeSource
import io.github.fianna76.studypack.alarm.ChallengeProgress
import io.github.fianna76.studypack.alarm.ChallengeRules
import io.github.fianna76.studypack.data.QuizContent
import io.github.fianna76.studypack.data.SOURCE_ALARM
import io.github.fianna76.studypack.data.SOURCE_REELS
import io.github.fianna76.studypack.quiz.QuestionHistory
import io.github.fianna76.studypack.quiz.QuestionKey
import io.github.fianna76.studypack.reels.GateFormat
import io.github.fianna76.studypack.reels.ReelsBudget
import io.github.fianna76.studypack.reels.ReelsStore
import java.time.LocalDate
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.quiz.SessionBuilder
import io.github.fianna76.studypack.quiz.SessionQuestion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

data class ChallengeUiState(
    val loading: Boolean = true,
    /** No alarm is ringing (opened from an old notification, or already turned off elsewhere). */
    val notRinging: Boolean = false,
    /** The packs have no questions left (all deleted): the alarm can be turned off without them. */
    val noQuestions: Boolean = false,
    val label: String = "",
    val rules: ChallengeRules = ChallengeRules(),
    val progress: ChallengeProgress = ChallengeProgress(),
    val question: SessionQuestion? = null,
    val topicName: String? = null,
    /** The option chosen for [question] (display position), once answered. */
    val answer: Int? = null,
    /** The rules are met: the alarm has stopped. */
    val finished: Boolean = false,
    /** This week's format hides the answers until "Show answers" (recall first). */
    val recallFirst: Boolean = false,
    val optionsShown: Boolean = true,
    /** Reels: the cooldown after an interval ran out, in ms left (no questions until it ends). */
    val cooldownMs: Long = 0,
) {
    val answered: Boolean get() = answer != null
    val answeredRight: Boolean get() = question != null && answer == question.correctIndex
    val endedByWrong: Boolean get() = finished && progress.endedByWrong(rules)
}

/**
 * The questions that turn a ringing alarm off. Questions come from the alarm's packs in a shuffled order seeded by the
 * alarm, so the same questions come back if the screen (or the app) is restarted; every answer is saved at once, and
 * counts towards the question's history like a tutor-mode quiz answer.
 */
class ChallengeViewModel(
    private val store: ChallengeSource,
    private val repository: StudyRepository,
    /** Where the answers are logged from: [SOURCE_ALARM] or [SOURCE_REELS]. */
    private val source: String = SOURCE_ALARM,
    /** Reels only: this week's question format, and the cooldown before questions can unlock Reels again. */
    private val reels: ReelsStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * How long to show the spinner for an alarm that is only starting ("Try it now" opens this screen straight away)
     * before saying none is ringing. It keeps waiting after that: an alarm that starts later still shows up here.
     */
    private val startWaitMs: Long = 3_000,
) : ViewModel() {

    private val state = MutableStateFlow(ChallengeUiState())
    val uiState: StateFlow<ChallengeUiState> = state.asStateFlow()

    private val mutex = Mutex()
    private var content: QuizContent? = null
    private val rounds = HashMap<Int, List<SessionQuestion>>()
    private var seed = 0L
    private var history: Map<QuestionKey, QuestionHistory> = emptyMap()
    private var format = GateFormat.PLAIN
    private var loadedAt = 0L

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val notYet = viewModelScope.launch {
            delay(startWaitMs)
            state.value = ChallengeUiState(loading = false, notRinging = true)
        }
        val active = store.active
            .onEach { if (it?.isComplete == true) store.clearActive() }
            .filterNotNull()
            .first { !it.isComplete }
        notYet.cancel()
        state.value = ChallengeUiState()
        seed = active.seed
        val packIds = packIds(active.rules)
        val content = repository.quizContent(packIds).also { content = it }
        history = repository.history(packIds)
        loadedAt = clock()
        reels?.let { store ->
            val settings = store.currentSettings()
            format = ReelsBudget.format(LocalDate.now().toEpochDay(), settings)
            val cooldown = store.currentUsage().cooldownLeftMs(settings, loadedAt)
            if (cooldown > 0) {
                state.value = ChallengeUiState(loading = false, label = active.label, rules = active.rules, progress = active.progress, cooldownMs = cooldown)
                viewModelScope.launch {
                    delay(cooldown)
                    show(active)
                }
                return
            }
        }
        if (content.questions.isEmpty()) {
            state.value = ChallengeUiState(loading = false, noQuestions = true, label = active.label, rules = active.rules, progress = active.progress)
            return
        }
        show(active)
    }

    /** The alarm's packs that still exist, or every pack when it names none (or none of them is left). */
    private suspend fun packIds(rules: ChallengeRules): List<String> {
        val all = repository.allPacks().sortedBy { it.id }.map { it.id }
        return rules.packIds.filter { it in all }.ifEmpty { all }
    }

    private fun show(active: ActiveAlarm) {
        val question = questionAt(active.asked)
        state.value = ChallengeUiState(
            loading = false,
            label = active.label,
            rules = active.rules,
            progress = active.progress,
            question = question,
            topicName = question?.let { content?.topicNames?.get(it.question.topicId) },
            recallFirst = format == GateFormat.RECALL_FIRST,
            optionsShown = format != GateFormat.RECALL_FIRST,
        )
    }

    /** Recall first: shows the answers. */
    fun showOptions() = state.update { it.copy(optionsShown = true) }

    private fun questionAt(index: Int): SessionQuestion? {
        val pool = content?.questions.orEmpty()
        if (pool.isEmpty()) return null
        val size = SessionBuilder.slotCount(pool)
        val round = index / size
        // Questions due for review come first, so the gates double as spaced practice; each pass is ordered afresh
        // from the history as it was when the questions came up, so a restart asks the same ones.
        val order = rounds.getOrPut(round) {
            SessionBuilder.gateOrder(pool, history, loadedAt, Random(seed + round), missesFirst = format == GateFormat.MISSES_FIRST)
        }
        return order.getOrNull(index % size)
    }

    fun choose(option: Int) {
        val current = state.value
        val question = current.question ?: return
        if (current.answered || current.finished || !current.optionsShown) return
        val right = option == question.correctIndex
        state.update { it.copy(answer = option) }
        viewModelScope.launch {
            mutex.withLock {
                repository.recordAnswer(question.question.key, right, tutorMode = true, source = source)
                val updated = store.recordAnswer(right) ?: return@withLock
                val done = updated.isComplete
                // Meeting the rules turns the alarm off at once: the ringing service stops when this clears.
                if (done) store.clearActive()
                state.update { it.copy(progress = updated.progress, finished = done) }
            }
        }
    }

    /** Moves on to the next question after an answer. */
    fun next() {
        if (!state.value.answered || state.value.finished) return
        viewModelScope.launch {
            mutex.withLock {
                val active = store.currentActive()
                if (active == null) {
                    state.update { it.copy(notRinging = !it.finished) }
                    return@withLock
                }
                show(active)
            }
        }
    }

    /** With no questions to ask (every pack was deleted), the alarm can be turned off as it is. */
    fun turnOffWithoutQuestions() {
        if (!state.value.noQuestions) return
        viewModelScope.launch {
            store.clearActive()
            state.update { it.copy(finished = true) }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                ChallengeViewModel(container.alarmStore, container.repository)
            }
        }

        /** The questions that unlock Instagram Reels ([io.github.fianna76.studypack.reels.ReelsStore]). */
        val ReelsFactory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                ChallengeViewModel(container.reelsStore, container.repository, SOURCE_REELS, container.reelsStore)
            }
        }
    }
}
