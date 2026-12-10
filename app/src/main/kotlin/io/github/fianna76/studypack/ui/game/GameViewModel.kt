package io.github.fianna76.studypack.ui.game

import android.content.res.AssetManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.game.GameEngine
import io.github.fianna76.studypack.game.GamePhase
import io.github.fianna76.studypack.game.GameQuestion
import io.github.fianna76.studypack.game.GameServer
import io.github.fianna76.studypack.game.PlayerEvent
import io.github.fianna76.studypack.game.PublicState
import io.github.fianna76.studypack.game.RelayConnection
import io.github.fianna76.studypack.quiz.QuizCategory
import io.github.fianna76.studypack.quiz.QuizLength
import io.github.fianna76.studypack.quiz.SessionBuilder
import io.github.fianna76.studypack.ui.navigation.GameRoute
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

data class GameUiState(
    val loading: Boolean = true,
    val error: String? = null,
    /** The local network address players on the same Wi-Fi open; `null` when this device is on no network. */
    val joinUrl: String? = null,
    val otherAddresses: List<String> = emptyList(),
    val state: PublicState? = null,
    /** The online room (any network, eduroam included), when a relay is set up. */
    val onlineCode: String? = null,
    val onlineUrl: String? = null,
    val onlineStatus: RelayConnection.Status? = null,
    /** The relay's address, or `null` when none is set up. */
    val relay: String? = null,
    /** The title of the quiz queued to play next, once this one ends. */
    val upNext: String? = null,
) {
    val isOnline: Boolean get() = onlineStatus == RelayConnection.Status.ONLINE
}

/**
 * Hosts a group game ("Play together") from a quiz setup: builds the questions as a quiz would, starts [GameServer]
 * on the local network, feeds player events to the [GameEngine] and broadcasts its state. The engine is only touched
 * on the main thread; the server does its network work on its own threads.
 */
class GameViewModel(
    private val route: GameRoute,
    private val repository: StudyRepository,
    private val assets: AssetManager,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val addresses: () -> List<String> = GameServer::localAddresses,
    /** The online relay's address, or `null` for local network only. */
    private val relayUrl: suspend () -> String? = { null },
    private val saveRelayUrl: suspend (String) -> Unit = {},
    /** Quizzes set up to play next in this game ("Play another quiz"), opened in the same lobby. */
    private val nextGames: Flow<GameRoute> = emptyFlow(),
) : ViewModel() {

    private val _uiState = MutableStateFlow(GameUiState())
    val uiState: StateFlow<GameUiState> = _uiState.asStateFlow()

    private var engine: GameEngine? = null
    private var server: GameServer? = null
    private var online: RelayConnection? = null
    private var lastBroadcast = 0L

    /** The quiz queued while one was being played: its title and questions. */
    private var queued: Pair<String, List<GameQuestion>>? = null

    init {
        viewModelScope.launch { open() }
    }

    private suspend fun open() {
        val questions = buildQuestions(route)
        if (questions.isEmpty()) {
            _uiState.value = GameUiState(loading = false, error = "No questions to ask.")
            return
        }
        val game = GameEngine(route.title, questions)
        engine = game
        val relay = relayUrl()
        if (relay != null) {
            online = RelayConnection(
                relay,
                onEvent = { event -> viewModelScope.launch(Dispatchers.Main.immediate) { onEvent(event) } },
                onStatus = { status -> viewModelScope.launch(Dispatchers.Main.immediate) { _uiState.value = _uiState.value.copy(onlineStatus = status) } },
            )
        }
        // The local server (players on the same Wi-Fi); if it can't start, an online room still can carry the game.
        val started = try {
            withContext(io) {
                val page = assets.open("player/index.html").use { it.readBytes() }
                val katex = assets.open("player/katex.js").use { it.readBytes() }
                GameServer(page, katex) { event -> viewModelScope.launch(Dispatchers.Main.immediate) { onEvent(event) } } to addresses()
            }
        } catch (e: Exception) {
            if (online == null) {
                _uiState.value = GameUiState(loading = false, error = "The game could not start: ${e.message ?: e.javaClass.simpleName}")
                return
            }
            null
        }
        server = started?.first
        val ips = started?.second.orEmpty()
        val port = started?.first?.port ?: 0
        _uiState.value = GameUiState(
            loading = false,
            joinUrl = ips.firstOrNull()?.let { "http://$it:$port" },
            otherAddresses = ips.drop(1).map { "$it:$port" },
            error = if (ips.isEmpty() && online == null) "This device is not on a network. Connect to Wi-Fi, or turn on its hotspot and have players join that." else null,
            onlineCode = online?.code,
            onlineUrl = online?.url,
            onlineStatus = online?.let { RelayConnection.Status.CONNECTING },
            relay = relay,
        )
        withContext(io) { online?.start() }
        publish()
        viewModelScope.launch { nextGames.collect { queue(it) } }
        viewModelScope.launch {
            while (true) {
                delay(TICK_MS)
                tick()
            }
        }
    }

    private suspend fun buildQuestions(route: GameRoute): List<GameQuestion> {
        val content = repository.quizContent(route.packIds)
        // Players' phones show text only, so questions built around a diagram are left out of games.
        val excluded = route.excludedCategories.mapNotNull(QuizCategory::of).toSet()
        val pool = SessionBuilder.filterPool(content.questions.filter { it.diagrams == null }, route.topicIds?.toSet(), route.demoAskedOnly, excluded)
        val length = runCatching { QuizLength.valueOf(route.length) }.getOrDefault(QuizLength.WARM_UP)
        val needsHistory = length == QuizLength.WEAK_SPOTS || length == QuizLength.MARKED_FOR_REVISION || length == QuizLength.NOT_YET_ANSWERED
        val history = if (needsHistory) repository.history(route.packIds) else emptyMap()
        return SessionBuilder.build(pool, length, history, Random(route.seed), route.count).map { sq ->
            GameQuestion(
                prompt = sq.question.prompt,
                options = sq.options,
                correct = sq.correctIndex,
                explanation = sq.question.explanation,
                sayIt = sq.question.sayIt,
                topic = content.topicNames[sq.question.topicId] ?: sq.question.topicId,
            )
        }
    }

    private fun onEvent(event: PlayerEvent) {
        val game = engine ?: return
        when (event) {
            is PlayerEvent.Join -> game.join(event.id, event.name)
            is PlayerEvent.Answer -> if (!game.answer(event.id, event.question, event.choice, clock())) return
            is PlayerEvent.Control -> if (!game.control(event.id, event.action, event.arg, clock())) return
        }
        publish()
    }

    private fun tick() {
        val game = engine ?: return
        val now = clock()
        when {
            game.shouldReveal(now) -> {
                game.reveal(now)
                publish()
            }
            // The reveal or the leaderboard has been up for 30 s: on to the next step.
            game.shouldAdvance(now) -> {
                game.next(now)
                publish()
            }
            // The "next in" countdown on this screen.
            game.phase == GamePhase.REVEAL || game.phase == GamePhase.LEADERBOARD -> show(now)
            // Keeps the time left accurate for players who join or reconnect mid-question.
            game.phase == GamePhase.QUESTION && now - lastBroadcast > 2_000 -> publish()
            // The countdown on this screen.
            game.phase == GamePhase.QUESTION -> show(now)
        }
    }

    /** Sends the state to the players and shows it here. */
    private fun publish() {
        val game = engine ?: return
        val now = clock()
        lastBroadcast = now
        val state = game.publicState(now)
        val json = state.toString()
        server?.broadcast(json)
        online?.broadcast(json)
        _uiState.value = _uiState.value.copy(state = PublicState.from(state))
    }

    private fun show(now: Long) {
        val game = engine ?: return
        _uiState.value = _uiState.value.copy(state = PublicState.from(game.publicState(now)))
    }

    /**
     * The next quiz of this game: in the lobby or after the final results, its lobby opens straight away, with everyone
     * still in it; mid-quiz it waits until this one ends ([openQueued]).
     */
    private suspend fun queue(next: GameRoute) {
        val game = engine ?: return
        val questions = buildQuestions(next)
        if (questions.isEmpty()) return
        if (game.phase == GamePhase.LOBBY || game.phase == GamePhase.END) {
            queued = null
            _uiState.value = _uiState.value.copy(upNext = null)
            act { game.load(next.title, questions) }
        } else {
            queued = next.title to questions
            _uiState.value = _uiState.value.copy(upNext = next.title)
        }
    }

    /** Opens the lobby of the quiz queued to play next. */
    fun openQueued() {
        val (title, questions) = queued ?: return
        queued = null
        _uiState.value = _uiState.value.copy(upNext = null)
        act { engine?.load(title, questions) }
    }

    fun setDuration(ms: Long) = act { engine?.setDuration(ms) }

    fun start() = act { engine?.start(clock()) }

    fun revealNow() = act { engine?.reveal(clock()) }

    fun next() = act { engine?.next(clock()) }

    fun finish() = act { engine?.finish(clock()) }

    fun makeHost(id: String) = act { engine?.transferHost(id) }

    fun remove(id: String) = act { engine?.remove(id) }

    private fun act(change: () -> Unit) {
        change()
        publish()
    }

    /** Saves the online relay's address; it is used from the next game. */
    fun saveRelay(url: String) {
        viewModelScope.launch { saveRelayUrl(url) }
    }

    override fun onCleared() {
        server?.stop()
        online?.stop()
    }

    companion object {
        private const val TICK_MS = 200L

        fun factory(route: GameRoute): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as StudyPackApplication
                GameViewModel(
                    route,
                    app.container.repository,
                    app.assets,
                    relayUrl = { app.container.gameSettings.currentRelay() },
                    saveRelayUrl = { app.container.gameSettings.setRelay(it) },
                    nextGames = app.container.nextGame,
                )
            }
        }
    }
}
