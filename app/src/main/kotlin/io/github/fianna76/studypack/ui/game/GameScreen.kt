package io.github.fianna76.studypack.ui.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.game.GameEngine
import io.github.fianna76.studypack.game.PublicState
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.MathText
import io.github.fianna76.studypack.ui.navigation.GameRoute
import io.nayuki.qrcodegen.QrCode

/** The four answer colours and shapes, as on the players' phones. */
private val TILE_COLORS = listOf(Color(0xFFE21B3C), Color(0xFF1368CE), Color(0xFFD89E00), Color(0xFF26890C))
private val SHAPES = listOf("▲", "◆", "●", "■")
private const val LETTERS = "ABCD"

@Composable
fun GameScreen(
    route: GameRoute,
    onExit: () -> Unit,
    /** Opens the screen to pick the next quiz of this game, which then opens in the same lobby. */
    onPickNext: () -> Unit = {},
    viewModel: GameViewModel = viewModel(factory = GameViewModel.factory(route))) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    // Everyone watches this screen: it stays on while hosting.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    GameContent(
        ui = ui,
        // The quiz being played: the game may have moved on to another one since it started.
        title = ui.state?.title ?: route.title,
        actions = GameActions(
            onExit = onExit,
            onPickNext = onPickNext,
            onOpenQueued = viewModel::openQueued,
            onDuration = viewModel::setDuration,
            onStart = viewModel::start,
            onReveal = viewModel::revealNow,
            onNext = viewModel::next,
            onFinish = viewModel::finish,
            onRemove = viewModel::remove,
            onMakeHost = viewModel::makeHost,
            onSaveRelay = viewModel::saveRelay,
        ),
    )
}

class GameActions(
    val onExit: () -> Unit = {},
    val onDuration: (Long) -> Unit = {},
    val onStart: () -> Unit = {},
    val onReveal: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onFinish: () -> Unit = {},
    val onRemove: (String) -> Unit = {},
    val onMakeHost: (String) -> Unit = {},
    val onSaveRelay: (String) -> Unit = {},
    /** Pick another quiz for this game; everyone stays in. */
    val onPickNext: () -> Unit = {},
    /** Open the lobby of the quiz queued to play next. */
    val onOpenQueued: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameContent(ui: GameUiState, title: String, actions: GameActions) {
    var ending by rememberSaveable { mutableStateOf(false) }
    val state = ui.state
    val playing = state != null && state.phase != "lobby" && state.phase != "end"
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { BackButton { if (playing) ending = true else actions.onExit() } },
                actions = {
                    if (playing) {
                        // Queue the next quiz while this one plays: its lobby opens when this one ends.
                        TextButton(onClick = actions.onPickNext) { Text(stringResource(R.string.game_queue_next)) }
                        TextButton(onClick = { ending = true }) { Text(stringResource(R.string.game_end)) }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                ui.loading -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state == null -> Text(ui.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                state.phase == "lobby" -> Lobby(ui, state, actions)
                state.phase == "question" && state.question != null -> QuestionPhase(ui, state, actions)
                state.phase == "reveal" && state.question != null && state.reveal != null -> RevealPhase(state, actions)
                state.phase == "leaderboard" -> LeaderboardPhase(state, actions)
                state.phase == "end" -> EndPhase(ui, state, actions)
            }
            if (playing && ui.upNext != null) {
                Text(
                    stringResource(R.string.game_up_next, ui.upNext),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (ending) {
        AlertDialog(
            onDismissRequest = { ending = false },
            title = { Text(stringResource(R.string.game_end_title)) },
            text = { Text(stringResource(R.string.game_end_body)) },
            confirmButton = {
                TextButton(onClick = {
                    ending = false
                    actions.onFinish()
                }) { Text(stringResource(R.string.game_end)) }
            },
            dismissButton = { TextButton(onClick = { ending = false }) { Text(stringResource(R.string.quiz_keep_going)) } },
        )
    }
}

/** A QR code of [text], drawn module by module. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier) {
    val qr = remember(text) { QrCode.encodeText(text, QrCode.Ecc.MEDIUM) }
    val description = stringResource(R.string.game_qr_description, text)
    Canvas(
        modifier
            .aspectRatio(1f)
            .background(Color.White, RoundedCornerShape(12.dp))
            .semantics { contentDescription = description },
    ) {
        val quiet = 4
        val cells = qr.size + quiet * 2
        val cell = size.minDimension / cells
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            if (qr.getModule(x, y)) drawRect(Color.Black, Offset((x + quiet) * cell, (y + quiet) * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Lobby(ui: GameUiState, state: PublicState, actions: GameActions) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.isOnline && ui.onlineUrl != null && ui.onlineCode != null) {
                // The online room: players on any network (eduroam included) join by the QR code or the room code.
                Text(stringResource(R.string.game_online_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.game_online_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                QrImage(ui.onlineUrl, Modifier.widthIn(max = 260.dp).fillMaxWidth())
                Text(ui.onlineCode, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.ExtraBold, letterSpacing = 6.sp)
                Text(ui.relay.orEmpty().removePrefix("https://"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                ui.joinUrl?.let { Text(stringResource(R.string.game_same_wifi_too, it.removePrefix("http://")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                Text(stringResource(R.string.game_join_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.game_join_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                ui.joinUrl?.let { url ->
                    QrImage(url, Modifier.widthIn(max = 260.dp).fillMaxWidth())
                    Text(url.removePrefix("http://"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                }
                if (ui.otherAddresses.isNotEmpty()) {
                    Text(stringResource(R.string.game_other_networks, ui.otherAddresses.joinToString(" · ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (ui.onlineStatus != null) {
                    Text(
                        stringResource(if (ui.onlineStatus == io.github.fianna76.studypack.game.RelayConnection.Status.CONNECTING) R.string.game_online_connecting else R.string.game_online_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
            if (ui.relay == null) RelaySetting(actions.onSaveRelay)
        }
    }
    Text(pluralStringResource(R.plurals.game_players, state.players.size, state.players.size), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.players.isEmpty()) Text(stringResource(R.string.game_waiting), color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.players.forEach { p ->
            var menu by remember { mutableStateOf(false) }
            Box {
                InputChip(
                    selected = p.id == state.hostId,
                    onClick = { menu = true },
                    label = { Text(if (p.id == state.hostId) "👑 ${p.name}" else p.name) },
                    trailingIcon = { Icon(painterResource(R.drawable.ic_more_vert), contentDescription = null, Modifier.size(16.dp)) },
                )
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (p.id != state.hostId) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.game_make_host, p.name)) }, onClick = {
                            menu = false
                            actions.onMakeHost(p.id)
                        })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.game_remove, p.name)) }, onClick = {
                        menu = false
                        actions.onRemove(p.id)
                    })
                }
            }
        }
    }
    Text(
        state.players.firstOrNull { it.id == state.hostId }?.let { stringResource(R.string.game_host_is, it.name) } ?: stringResource(R.string.game_host_first),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(stringResource(R.string.game_time_per_question), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GameEngine.DURATIONS.forEach { ms ->
            FilterChip(selected = state.durationMs == ms, onClick = { actions.onDuration(ms) }, label = { Text(stringResource(R.string.game_seconds, (ms / 1000).toInt())) })
        }
    }
    Text(pluralStringResource(R.plurals.game_question_count, state.total, state.total) + " " + stringResource(R.string.game_scoring), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(onClick = actions.onStart, enabled = state.players.isNotEmpty() && ui.joinUrl != null, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(stringResource(R.string.game_start))
    }
    OutlinedButton(onClick = actions.onPickNext, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.game_change_quiz))
    }
}

@Composable
private fun Tiles(options: List<String>, correct: Int? = null, counts: List<Int>? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, option ->
            val faded = correct != null && i != correct
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .background(TILE_COLORS[i].copy(alpha = if (faded) 0.35f else 1f), RoundedCornerShape(14.dp))
                    .then(if (correct == i) Modifier.border(4.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(14.dp)) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(SHAPES[i], color = Color.White, fontSize = 22.sp)
                MathText(option, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Color.White)
                counts?.let { Text("${it[i]}", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun QuestionHeader(state: PublicState, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.game_question_of, state.q + 1, state.total, state.question?.topic.orEmpty()).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun QuestionPhase(ui: GameUiState, state: PublicState, actions: GameActions) {
    val question = state.question!!
    val seconds = ((state.remainingMs + 999) / 1000).toInt()
    QuestionHeader(state) {
        Text("$seconds", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = if (seconds <= 5) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
    LinearProgressIndicator(progress = { state.remainingMs.toFloat() / state.durationMs }, modifier = Modifier.fillMaxWidth())
    MathText(question.prompt, style = MaterialTheme.typography.headlineSmall)
    Tiles(question.options)
    val answered = state.players.count { it.answered }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.game_answered, answered, state.players.size), Modifier.weight(1f))
        FilledTonalButton(onClick = actions.onReveal) { Text(stringResource(R.string.game_reveal_now)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        state.players.forEach { p ->
            Box(Modifier.size(10.dp).background(if (p.answered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, CircleShape))
        }
    }
    ui.joinUrl?.let { Text(stringResource(R.string.game_join_short, it.removePrefix("http://")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun RevealPhase(state: PublicState, actions: GameActions) {
    val question = state.question!!
    val r = state.reveal!!
    QuestionHeader(state)
    MathText(question.prompt, style = MaterialTheme.typography.titleLarge)
    Tiles(question.options, r.correct, r.counts)
    val group = when {
        r.groupChoice == null && r.answeredCount == 0 -> stringResource(R.string.game_group_none)
        r.groupChoice == null -> stringResource(R.string.game_group_split)
        r.groupRight -> stringResource(R.string.game_group_right, "${SHAPES[r.groupChoice]} ${LETTERS[r.groupChoice]}")
        else -> stringResource(R.string.game_group_wrong, "${SHAPES[r.groupChoice]} ${LETTERS[r.groupChoice]}")
    }
    Text(
        group + " " + stringResource(R.string.game_right_count, r.rightCount, state.players.size),
        style = MaterialTheme.typography.titleMedium,
        color = if (r.groupRight) Color(0xFF1B7A3D) else MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.quiz_explanation).uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MathText(r.explanation)
            r.sayIt?.let {
                Text(stringResource(R.string.quiz_say_it).uppercase(), style = MaterialTheme.typography.labelMedium, color = Color(0xFF8A5300))
                MathText(it)
            }
        }
    }
    Button(onClick = actions.onNext, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(stringResource(if (state.q + 1 >= state.total) R.string.game_final_results else R.string.game_leaderboard))
    }
    NextIn(state)
}

@Composable
private fun Board(players: List<PublicState.Ranked>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        players.forEach { p ->
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${p.rank}", Modifier.width(32.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text("%,d".format(p.score), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun LeaderboardPhase(state: PublicState, actions: GameActions) {
    Text(stringResource(R.string.game_leaderboard), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Board(state.leaderboard.take(8))
    Button(onClick = actions.onNext, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.game_next_question)) }
    NextIn(state)
}

/** "Moves on in 23 s": the reveal and the leaderboard continue by themselves after 30 s. */
@Composable
private fun NextIn(state: PublicState) {
    if (state.nextInMs <= 0) return
    Text(
        stringResource(R.string.game_next_in, ((state.nextInMs + 999) / 1000).toInt()),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun EndPhase(ui: GameUiState, state: PublicState, actions: GameActions) {
    Text(stringResource(R.string.game_final_results), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    val top = state.leaderboard.take(3)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.Bottom) {
        listOf(1, 0, 2).forEach { i ->
            val p = top.getOrNull(i)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                if (p != null) {
                    Text(p.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2)
                    Text("%,d".format(p.score), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(listOf(110, 80, 56)[p.rank.coerceIn(1, 3) - 1].dp)
                            .background(listOf(Color(0xFFD89E00), Color(0xFF8A8FA3), Color(0xFFA0602C))[p.rank.coerceIn(1, 3) - 1], RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                        contentAlignment = Alignment.TopCenter,
                    ) { Text("${p.rank}", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                }
            }
        }
    }
    if (state.leaderboard.size > 3) Board(state.leaderboard.drop(3))
    state.summary?.let { s ->
        Text(stringResource(R.string.game_review_title, s.groupRightCount, s.questions.size), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        s.questions.forEachIndexed { i, q -> ReviewCard(i, q) }
    }
    // Another quiz in the same game: everyone stays, and its lobby opens on their screens.
    if (ui.upNext != null) {
        Button(onClick = actions.onOpenQueued, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(stringResource(R.string.game_open_next, ui.upNext))
        }
    } else {
        Button(onClick = actions.onPickNext, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(stringResource(R.string.game_play_another))
        }
    }
    OutlinedButton(onClick = actions.onExit, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.game_done)) }
}

/** One question played, to review at the end: tap to see the right answer, the votes and the explanation. */
@Composable
private fun ReviewCard(index: Int, q: PublicState.SummaryQuestion) {
    var open by rememberSaveable(index) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, onClick = { open = !open }) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (q.groupRight) "✓" else "✗", color = if (q.groupRight) Color(0xFF1B7A3D) else MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                MathText("${index + 1}. ${q.prompt}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.game_review_right, q.rightCount, q.answeredCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                Text(q.topic.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Tiles(q.options, q.correctIndex, q.counts)
                val choice = q.groupChoice
                Text(
                    when {
                        choice == null && q.answeredCount == 0 -> stringResource(R.string.game_group_none)
                        choice == null -> stringResource(R.string.game_group_split)
                        q.groupRight -> stringResource(R.string.game_group_right, "${SHAPES[choice]} ${LETTERS[choice]}")
                        else -> stringResource(R.string.game_group_wrong, "${SHAPES[choice]} ${LETTERS[choice]}")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (q.groupRight) Color(0xFF1B7A3D) else MaterialTheme.colorScheme.error,
                )
                Text(stringResource(R.string.quiz_explanation).uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MathText(q.explanation)
                q.sayIt?.let {
                    Text(stringResource(R.string.quiz_say_it).uppercase(), style = MaterialTheme.typography.labelMedium, color = Color(0xFF8A5300))
                    MathText(it)
                }
            } else {
                Text(stringResource(R.string.game_review_tap), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The online relay's address, for games across networks (eduroam included). Used from the next game. */
@Composable
private fun RelaySetting(onSave: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf("") }
    var saved by rememberSaveable { mutableStateOf(false) }
    val valid = io.github.fianna76.studypack.game.RelayConnection.normalize(value) != null
    if (saved) {
        Text(stringResource(R.string.game_relay_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = { value = it },
            label = { Text(stringResource(R.string.game_relay_label)) },
            placeholder = { Text("studypack-relay.your-name.workers.dev") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { onSave(value); saved = true }, enabled = valid) { Text(stringResource(R.string.game_relay_save)) }
    }
}

/** "Join a game": players don't need the app; this opens the host's address in the browser. */
@Composable
fun JoinGameDialog(onJoin: (String) -> Unit, onDismiss: () -> Unit, relay: String? = null) {
    var address by rememberSaveable { mutableStateOf("") }
    val typed = address.trim()
    // A room code (online, any network) or an address on the same Wi-Fi.
    val isCode = ROOM_CODE.matches(typed)
    val url = when {
        typed.isEmpty() -> ""
        isCode -> relay?.let { "$it/r/${typed.uppercase()}" } ?: ""
        typed.startsWith("http://") || typed.startsWith("https://") -> typed
        else -> "http://$typed"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.game_join_a_game)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.game_join_help))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(stringResource(R.string.game_join_address)) },
                    placeholder = { Text(if (relay != null) "K7P2Q" else "192.168.1.20:8765") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isCode && relay == null) {
                    Text(stringResource(R.string.game_join_code_needs_relay), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onJoin(url) }, enabled = url.isNotEmpty()) { Text(stringResource(R.string.game_join_open)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private val ROOM_CODE = Regex("^[A-Za-z0-9]{4,8}$")
