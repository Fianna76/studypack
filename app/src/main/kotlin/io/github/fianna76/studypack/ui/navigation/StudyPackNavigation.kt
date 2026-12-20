package io.github.fianna76.studypack.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.fianna76.studypack.ui.alarm.AlarmEditScreen
import io.github.fianna76.studypack.ui.alarm.AlarmsScreen
import io.github.fianna76.studypack.ui.game.GameScreen
import io.github.fianna76.studypack.ui.game.NextQuizScreen
import io.github.fianna76.studypack.ui.game.PlayerScreen
import io.github.fianna76.studypack.ui.library.LibraryScreen
import io.github.fianna76.studypack.ui.memorise.MemoriseScreen
import io.github.fianna76.studypack.ui.module.ModuleScreen
import io.github.fianna76.studypack.ui.pdf.PdfScreen
import io.github.fianna76.studypack.ui.quiz.QuizScreen
import io.github.fianna76.studypack.ui.rsvp.RsvpScreen
import io.github.fianna76.studypack.ui.setup.SetupScreen
import io.github.fianna76.studypack.ui.sync.SyncScreen
import kotlinx.serialization.Serializable

/** Modules with their packs and notes; the start destination. */
@Serializable
data object LibraryRoute : NavKey

/** One module: its notes PDFs and question packs. */
@Serializable
data class ModuleRoute(val moduleCode: String) : NavKey

/**
 * Quiz setup for every pack in a module, or for one pack ([packId]). [forGame]: setting up the next quiz of the group
 * game being hosted, which opens in its lobby.
 */
@Serializable
data class SetupRoute(val moduleCode: String, val packId: String? = null, val forGame: Boolean = false) : NavKey

/** Picking the next quiz of the group game being hosted (a module or a pack); its setup screen comes next. */
@Serializable
data object NextQuizRoute : NavKey

/**
 * A quiz session. Everything needed to rebuild it is here (the [seed] makes it reproducible);
 * answers in progress live in the quiz's saved state.
 */
@Serializable
data class QuizRoute(
    val moduleCode: String,
    val packIds: List<String>,
    /** Topic filter; `null` means all topics. */
    val topicIds: List<String>? = null,
    val demoAskedOnly: Boolean = false,
    /** A [io.github.fianna76.studypack.quiz.QuizLength] name, ignored for retries. */
    val length: String,
    val examMode: Boolean,
    /** The number of questions for the MIXED length (the slider); `null` for all. */
    val count: Int? = null,
    /** For "retry missed": the encoded keys of the questions to ask again. */
    val retryKeys: List<String> = emptyList(),
    val seed: Long,
    /** [io.github.fianna76.studypack.quiz.QuizCategory] names left out. */
    val excludedCategories: List<String> = emptyList(),
    /** The quiz after a memorisation run: the items played, as `packId/itemId` (questions are only theirs). */
    val memoriseKeys: List<String> = emptyList(),
) : NavKey

/**
 * Hosting a group game ("Play together") with the questions a quiz with these settings would ask. Players join from
 * their own phones or laptops on the same network.
 */
@Serializable
data class GameRoute(
    val title: String,
    val packIds: List<String>,
    val topicIds: List<String>? = null,
    val demoAskedOnly: Boolean = false,
    val length: String,
    /** The number of questions for the MIXED length (the slider); `null` for all. */
    val count: Int? = null,
    val seed: Long,
    /** [io.github.fianna76.studypack.quiz.QuizCategory] names left out. */
    val excludedCategories: List<String> = emptyList(),
) : NavKey

/** The memorisation helper for every pack in a module, or for one pack ([packId]). */
@Serializable
data class MemoriseRoute(val moduleCode: String, val packId: String? = null) : NavKey

/** Someone else's group game, played inside the app: the host's player page at [url]. */
@Serializable
data class PlayerRoute(val url: String) : NavKey

/** Drive sync settings and status. */
@Serializable
data object SyncRoute : NavKey

/** Quiz alarms, and guarding the phone's other alarms. */
@Serializable
data object AlarmsRoute : NavKey

/**
 * Editing a quiz alarm ([alarmId], or a new one when `null`), the guard's rules when [guard] is set, or the Instagram
 * Reels lock's time limits and questions when [reels] is set.
 */
@Serializable
data class AlarmEditRoute(val alarmId: Int? = null, val guard: Boolean = false, val reels: Boolean = false) : NavKey

/** The notes viewer. */
@Serializable
data class PdfRoute(val noteId: Long) : NavKey

/**
 * Speed reading a notes PDF, from [startPage] (zero-based) or, when `null`, from where reading
 * last stopped (the first section, past the title page and contents, the first time).
 */
@Serializable
data class RsvpRoute(val noteId: Long, val startPage: Int? = null) : NavKey

/**
 * App navigation built on Navigation 3: the back stack is plain, saveable state owned here, and
 * every entry gets its own ViewModelStore, so screen ViewModels are cleared when popped.
 */
@Composable
fun StudyPackNavigation(
    modifier: Modifier = Modifier,
    /** A screen to open on top (from an intent); [onRouteOpened] is called once it is. */
    openRoute: NavKey? = null,
    onRouteOpened: () -> Unit = {},
) {
    val backStack = rememberNavBackStack(LibraryRoute)
    LaunchedEffect(openRoute) {
        if (openRoute != null) {
            backStack.navigate(openRoute)
            onRouteOpened()
        }
    }
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        onBack = { backStack.removeLastOrNull() },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<LibraryRoute> {
                LibraryScreen(
                    onOpenModule = { backStack.navigate(ModuleRoute(it)) },
                    onOpenSync = { backStack.navigate(SyncRoute) },
                    onOpenAlarms = { backStack.navigate(AlarmsRoute) },
                    onJoinGame = { backStack.navigate(PlayerRoute(it)) },
                )
            }
            entry<ModuleRoute> { route ->
                ModuleScreen(
                    moduleCode = route.moduleCode,
                    onBack = { backStack.removeLastOrNull() },
                    onQuiz = { packId -> backStack.navigate(SetupRoute(route.moduleCode, packId)) },
                    onMemorise = { packId -> backStack.navigate(MemoriseRoute(route.moduleCode, packId)) },
                    onOpenNote = { backStack.navigate(PdfRoute(it)) },
                    onSpeedRead = { noteId, page -> backStack.navigate(RsvpRoute(noteId, page)) },
                )
            }
            entry<SetupRoute> { route ->
                SetupScreen(
                    moduleCode = route.moduleCode,
                    packId = route.packId,
                    forGame = route.forGame,
                    onBack = { backStack.removeLastOrNull() },
                    onStart = { backStack.navigate(it) },
                    onPlayTogether = { backStack.navigate(it) },
                    // Back to the game, whose lobby now has the quiz set up here.
                    onQueued = { while (backStack.size > 1 && backStack.last() !is GameRoute) backStack.removeLastOrNull() },
                )
            }
            entry<QuizRoute> { route ->
                QuizScreen(
                    route = route,
                    onExit = { backStack.removeLastOrNull() },
                    onRetry = { retry ->
                        // The retry replaces this session, so Back still returns to the setup screen.
                        backStack.removeLastOrNull()
                        backStack.add(retry)
                    },
                )
            }
            entry<MemoriseRoute> { route ->
                MemoriseScreen(
                    moduleCode = route.moduleCode,
                    packId = route.packId,
                    onBack = { backStack.removeLastOrNull() },
                    // The quiz replaces the helper, so Back from it returns to the module.
                    onQuiz = { quiz ->
                        backStack.removeLastOrNull()
                        backStack.navigate(quiz)
                    },
                )
            }
            entry<GameRoute> { route ->
                GameScreen(route = route, onExit = { backStack.removeLastOrNull() }, onPickNext = { backStack.navigate(NextQuizRoute) })
            }
            entry<NextQuizRoute> {
                NextQuizScreen(
                    onBack = { backStack.removeLastOrNull() },
                    onPick = { code, packId -> backStack.navigate(SetupRoute(code, packId, forGame = true)) },
                )
            }
            entry<PlayerRoute> { route ->
                PlayerScreen(url = route.url, onLeave = { backStack.removeLastOrNull() })
            }
            entry<AlarmsRoute> {
                AlarmsScreen(
                    onBack = { backStack.removeLastOrNull() },
                    onEdit = { backStack.navigate(it) },
                )
            }
            entry<AlarmEditRoute> { route ->
                AlarmEditScreen(route = route, onDone = { backStack.removeLastOrNull() })
            }
            entry<SyncRoute> {
                SyncScreen(onBack = { backStack.removeLastOrNull() })
            }
            entry<PdfRoute> { route ->
                PdfScreen(
                    noteId = route.noteId,
                    onBack = { backStack.removeLastOrNull() },
                    onSpeedRead = { page -> backStack.navigate(RsvpRoute(route.noteId, page)) },
                )
            }
            entry<RsvpRoute> { route ->
                RsvpScreen(noteId = route.noteId, startPage = route.startPage, onBack = { backStack.removeLastOrNull() })
            }
        },
    )
}

/** Pushes [route] unless it is already on top (guards against double taps). */
private fun NavBackStack<NavKey>.navigate(route: NavKey) {
    if (lastOrNull() != route) add(route)
}
