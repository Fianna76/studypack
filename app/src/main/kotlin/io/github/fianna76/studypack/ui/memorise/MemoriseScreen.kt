package io.github.fianna76.studypack.ui.memorise

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.quiz.MemoriseFrame
import io.github.fianna76.studypack.quiz.MemoriseKind
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.MathText
import io.github.fianna76.studypack.ui.components.QuizDiagram
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.navigation.QuizRoute
import io.github.fianna76.studypack.ui.theme.tabular
import java.util.Locale

@Composable
fun MemoriseScreen(
    moduleCode: String,
    packId: String?,
    onBack: () -> Unit,
    onQuiz: (QuizRoute) -> Unit,
    viewModel: MemoriseViewModel = viewModel(factory = MemoriseViewModel.factory(moduleCode, packId)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MemoriseContent(
        state = state,
        viewModel = viewModel,
        // Leaving mid-run keeps the place: coming back resumes on the same item. Stop ends the run.
        onBack = onBack,
        onQuiz = { viewModel.quizRoute()?.let(onQuiz) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoriseContent(state: MemoriseUiState, viewModel: MemoriseViewModel, onBack: () -> Unit, onQuiz: () -> Unit) {
    // Back from the settings of a run on hold returns to the run (paused), with the changes made.
    val backToRun = state.stage == MemoriseStage.SETUP && state.runOnHold && state.canStart
    BackHandler(enabled = backToRun) { viewModel.resumeRun(playNow = false) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(if (backToRun) ({ viewModel.resumeRun(playNow = false) }) else onBack) },
                actions = {
                    if (state.stage == MemoriseStage.PLAYING) {
                        IconButton(onClick = viewModel::openSettings) {
                            Icon(painterResource(R.drawable.ic_tune), contentDescription = stringResource(R.string.memorise_settings))
                        }
                    }
                },
                title = {
                    Column {
                        Text(stringResource(R.string.memorise_title))
                        Text(
                            state.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        },
        bottomBar = {
            when (state.stage) {
                MemoriseStage.SETUP -> Surface(tonalElevation = 3.dp) {
                    Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                        if (state.runOnHold) {
                            Button(
                                onClick = { viewModel.resumeRun() },
                                enabled = state.canStart,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null)
                                Text(stringResource(R.string.memorise_carry_on), modifier = Modifier.padding(start = 8.dp))
                            }
                            OutlinedButton(onClick = viewModel::start, enabled = state.canStart, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Text(stringResource(R.string.memorise_start_over))
                            }
                        } else {
                            Button(
                                onClick = viewModel::start,
                                enabled = state.canStart,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null)
                                Text(stringResource(R.string.memorise_start), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                        if (state.quizCount > 0) {
                            TextButton(onClick = onQuiz, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.memorise_quiz_only))
                            }
                        }
                    }
                }
                MemoriseStage.PLAYING -> PlayerControls(state, viewModel)
                MemoriseStage.DONE -> Surface(tonalElevation = 3.dp) {
                    Column(Modifier.navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.quizCount > 0) {
                            Button(onClick = onQuiz, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                                Icon(painterResource(R.drawable.ic_quiz), contentDescription = null)
                                Text(
                                    pluralStringResource(R.plurals.memorise_quiz_me, state.quizCount, state.quizCount),
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                        OutlinedButton(onClick = viewModel::start, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.memorise_again))
                        }
                        TextButton(onClick = viewModel::backToSetup, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.memorise_change))
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.isLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                state.stage == MemoriseStage.SETUP -> SetupPanel(state, viewModel)
                state.stage == MemoriseStage.PLAYING -> Player(state, viewModel)
                else -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(stringResource(R.string.memorise_done), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Text(
                        stringResource(if (state.quizCount > 0) R.string.memorise_done_quiz else R.string.memorise_done_no_quiz),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupPanel(state: MemoriseUiState, viewModel: MemoriseViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        if (state.kinds.isEmpty()) {
            Text(
                stringResource(R.string.memorise_none),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
            return@Column
        }
        if (state.runOnHold) {
            Text(
                stringResource(R.string.memorise_on_hold, state.heldAt.first, state.heldAt.second),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
            )
        }
        SectionHeader(stringResource(R.string.memorise_kinds))
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.kinds.forEach { chip ->
                val selected = chip.kind !in state.excludedKinds
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.toggleKind(chip.kind) },
                    label = { Text(stringResource(R.string.setup_topic_chip, kindName(chip.kind), chip.count)) },
                    leadingIcon = if (selected) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                    } else {
                        null
                    },
                )
            }
        }
        if (state.topics.size > 1) {
            SectionHeader(stringResource(R.string.setup_topics), Modifier.padding(top = 8.dp))
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.topics.forEach { (id, name) ->
                    val selected = id !in state.excludedTopics
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.toggleTopic(id) },
                        label = { Text(name) },
                        leadingIcon = if (selected) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        SectionHeader(stringResource(R.string.memorise_timing), Modifier.padding(top = 8.dp))
        val s = state.settings
        Stepper(stringResource(R.string.memorise_cue_time), seconds(s.cueMs), onMinus = { viewModel.updateSettings { it.copy(cueMs = it.cueMs - STEP_MS) } }) {
            viewModel.updateSettings { it.copy(cueMs = it.cueMs + STEP_MS) }
        }
        Stepper(stringResource(R.string.memorise_reveal_time), seconds(s.revealMs), onMinus = { viewModel.updateSettings { it.copy(revealMs = it.revealMs - STEP_MS) } }) {
            viewModel.updateSettings { it.copy(revealMs = it.revealMs + STEP_MS) }
        }
        Stepper(stringResource(R.string.memorise_pause_time), seconds(s.pauseMs), onMinus = { viewModel.updateSettings { it.copy(pauseMs = it.pauseMs - STEP_MS) } }) {
            viewModel.updateSettings { it.copy(pauseMs = it.pauseMs + STEP_MS) }
        }
        Stepper(stringResource(R.string.memorise_repeats), s.repeats.toString(), onMinus = { viewModel.updateSettings { it.copy(repeats = it.repeats - 1) } }) {
            viewModel.updateSettings { it.copy(repeats = it.repeats + 1) }
        }
        SwitchRow(
            stringResource(R.string.memorise_cycle),
            stringResource(if (s.cycle) R.string.memorise_cycle_on else R.string.memorise_cycle_off),
            s.cycle,
        ) { on -> viewModel.updateSettings { it.copy(cycle = on) } }
        SwitchRow(stringResource(R.string.memorise_shuffle), null, state.shuffle, viewModel::setShuffle)

        Text(
            pluralStringResource(R.plurals.memorise_summary, state.selected.size, state.selected.size, minutes(state.totalMs)),
            style = MaterialTheme.typography.bodyMedium.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        IconButton(onClick = onMinus) {
            Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.memorise_less, label))
        }
        Text(value, style = MaterialTheme.typography.titleMedium.tabular, modifier = Modifier.widthIn(min = 48.dp), textAlign = TextAlign.Center)
        IconButton(onClick = onPlus) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.memorise_more, label))
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
private fun Player(state: MemoriseUiState, viewModel: MemoriseViewModel) {
    val frame = state.frame ?: return
    val (position, count) = state.itemPosition
    Column(Modifier.fillMaxSize()) {
        LinearProgressIndicator(
            progress = { (state.frameIndex + 1f) / state.frames.size.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
        )
        var goTo by rememberSaveable { mutableStateOf(false) }
        TextButton(
            onClick = { goTo = true },
            modifier = Modifier.padding(horizontal = 4.dp),
        ) {
            Text(
                stringResource(R.string.memorise_position, position, count, frame.repeat, state.settings.repeats),
                style = MaterialTheme.typography.labelMedium.tabular,
            )
        }
        if (goTo) GoToItemDialog(count, onGo = { viewModel.goToItem(it); goTo = false }, onDismiss = { goTo = false })
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = stringResource(if (state.paused) R.string.rsvp_play else R.string.rsvp_pause),
                    onClick = viewModel::togglePause,
                ),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = frame,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "memorise-card",
            ) { shown -> MemoriseCard(shown, state.paused, viewModel) }
        }
    }
}

@Composable
private fun GoToItemDialog(count: Int, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val number = text.toIntOrNull()?.takeIf { it in 1..count }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.memorise_go_to)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter(Char::isDigit).take(4) },
                label = { Text(stringResource(R.string.memorise_go_to_label, count)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { number?.let(onGo) }),
            )
        },
        confirmButton = { TextButton(onClick = { number?.let(onGo) }, enabled = number != null) { Text(stringResource(R.string.memorise_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.memorise_cancel)) } },
    )
}

/**
 * One card: the cue; a sequence's steps one at a time; then the cue with its answer; then a blank pause. While paused, the
 * card also explains the item (its `explain`): on the answer or the blank pause it shows the answer with the explanation;
 * on the prompt or a step the answer stays hidden until "Show the answer" is tapped. Keep in step with desktop memorise.tsx.
 */
@Composable
private fun MemoriseCard(shownFrame: MemoriseFrame, paused: Boolean, viewModel: MemoriseViewModel) {
    val item = shownFrame.item
    val packId = viewModel.packOf(item)
    var peek by remember(shownFrame) { mutableStateOf(false) }
    val hidden = shownFrame.phase == MemoriseFrame.Phase.CUE || shownFrame.phase == MemoriseFrame.Phase.STEP
    val explaining = paused && (!hidden || peek)
    val frame = if (explaining) shownFrame.copy(phase = MemoriseFrame.Phase.REVEAL) else shownFrame
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (frame.phase == MemoriseFrame.Phase.PAUSE) return@Column
        Text(
            kindName(item.kind),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        val revealed = frame.phase == MemoriseFrame.Phase.REVEAL
        MathText(
            item.cue,
            style = if (revealed || frame.phase == MemoriseFrame.Phase.STEP) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        when (frame.phase) {
            MemoriseFrame.Phase.CUE -> viewModel.diagram(packId, item.cueDiagram)?.let {
                QuizDiagram(it, Modifier.padding(top = 16.dp), showTitle = false)
            }
            MemoriseFrame.Phase.STEP -> {
                Text(
                    stringResource(R.string.memorise_step, frame.step + 1, item.steps.size),
                    style = MaterialTheme.typography.labelLarge.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
                MathText(
                    item.steps[frame.step],
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            MemoriseFrame.Phase.REVEAL -> {
                if (item.kind == MemoriseKind.SEQUENCE) {
                    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item.steps.forEachIndexed { i, step ->
                            MathText("${i + 1}. $step", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                item.reveal?.let {
                    MathText(
                        it,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
                (viewModel.diagram(packId, item.revealDiagram) ?: viewModel.diagram(packId, item.cueDiagram))?.let {
                    QuizDiagram(it, Modifier.padding(top = 16.dp), showTitle = item.kind == MemoriseKind.DIAGRAM)
                }
                item.note?.let {
                    MathText(
                        it,
                        style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
            MemoriseFrame.Phase.PAUSE -> Unit
        }
        val explain = item.explain
        if (explaining && explain != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .padding(top = 16.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    // Taps on the explanation don't resume the run.
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.memorise_explanation),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    explain.split(Regex("\\n\\s*\\n")).forEach { para ->
                        MathText(para.trim(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (paused && hidden && !peek) {
            TextButton(onClick = { peek = true }, modifier = Modifier.padding(top = 16.dp)) {
                Text(stringResource(if (explain != null) R.string.memorise_show_answer_explain else R.string.memorise_show_answer))
            }
        }
    }
}

@Composable
private fun PlayerControls(state: MemoriseUiState, viewModel: MemoriseViewModel) {
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = viewModel::shuffleRest, enabled = state.itemPosition.first < state.selected.size - 1) {
                Icon(painterResource(R.drawable.ic_shuffle), contentDescription = stringResource(R.string.memorise_shuffle_rest))
            }
            IconButton(onClick = viewModel::previous) {
                Icon(painterResource(R.drawable.ic_skip_previous), contentDescription = stringResource(R.string.memorise_previous))
            }
            FilledIconButton(onClick = viewModel::togglePause) {
                Icon(
                    painterResource(if (state.paused) R.drawable.ic_play_arrow else R.drawable.ic_pause),
                    contentDescription = stringResource(if (state.paused) R.string.rsvp_play else R.string.rsvp_pause),
                )
            }
            IconButton(onClick = viewModel::next) {
                Icon(painterResource(R.drawable.ic_skip_next), contentDescription = stringResource(R.string.memorise_next))
            }
            IconButton(onClick = viewModel::stop) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.memorise_stop))
            }
        }
    }
}

@Composable
private fun kindName(kind: MemoriseKind): String = stringResource(
    when (kind) {
        MemoriseKind.ACRONYM -> R.string.memorise_kind_acronym
        MemoriseKind.TERM -> R.string.memorise_kind_term
        MemoriseKind.FORMULA -> R.string.memorise_kind_formula
        MemoriseKind.FORMULA_PART -> R.string.memorise_kind_formula_part
        MemoriseKind.DIAGRAM -> R.string.memorise_kind_diagram
        MemoriseKind.DIAGRAM_PART -> R.string.memorise_kind_diagram_part
        MemoriseKind.SEQUENCE -> R.string.memorise_kind_sequence
    },
)

private const val STEP_MS = 500L

private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f s", ms / 1000.0)

private fun minutes(ms: Long): String = String.format(Locale.ROOT, "%.1f", ms / 60_000.0)
