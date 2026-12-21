package io.github.fianna76.studypack.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.data.settings.QuizOptions
import io.github.fianna76.studypack.quiz.QuizCategory
import io.github.fianna76.studypack.quiz.QuizLength
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.navigation.GameRoute
import io.github.fianna76.studypack.ui.navigation.QuizRoute
import io.github.fianna76.studypack.ui.theme.tabular
import kotlin.math.roundToInt

@Composable
fun SetupScreen(
    moduleCode: String,
    packId: String?,
    onBack: () -> Unit,
    onStart: (QuizRoute) -> Unit,
    onPlayTogether: (GameRoute) -> Unit = {},
    /** For the next quiz of a group game: the screen offers only "Use in the lobby". */
    forGame: Boolean = false,
    onQueued: () -> Unit = {},
    viewModel: SetupViewModel = viewModel(factory = SetupViewModel.factory(moduleCode, packId)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SetupContent(
        state = state,
        subtitle = state.packTitle ?: moduleCode,
        actions = SetupActions(
            onBack = onBack,
            onLength = viewModel::selectLength,
            onCount = viewModel::setCount,
            onCountDone = viewModel::saveCount,
            onToggleTopic = viewModel::toggleTopic,
            onSelectAll = viewModel::selectAllTopics,
            onSelectNone = viewModel::deselectAllTopics,
            onClearFilters = viewModel::clearFilters,
            onDemoAsked = viewModel::setDemoAskedOnly,
            onToggleCategory = viewModel::toggleCategory,
            onExamMode = viewModel::setExamMode,
            onOptions = viewModel::setOptions,
            onStart = { viewModel.quizRoute()?.let(onStart) },
            onPlayTogether = { viewModel.gameRoute()?.let(onPlayTogether) },
            onQueue = { if (viewModel.queueForGame()) onQueued() },
        ),
        forGame = forGame,
    )
}

class SetupActions(
    val onBack: () -> Unit = {},
    val onLength: (QuizLength) -> Unit = {},
    /** The length slider moved. */
    val onCount: (Int) -> Unit = {},
    /** The length slider was let go. */
    val onCountDone: () -> Unit = {},
    val onToggleTopic: (String) -> Unit = {},
    val onSelectAll: () -> Unit = {},
    val onSelectNone: () -> Unit = {},
    /** Every topic back on and "Demo-asked only" off. */
    val onClearFilters: () -> Unit = {},
    val onDemoAsked: (Boolean) -> Unit = {},
    /** A kind of question (memorisation, calculation, diagram) switched in or out. */
    val onToggleCategory: (QuizCategory) -> Unit = {},
    val onExamMode: (Boolean) -> Unit = {},
    /** How questions are asked changed (recall first, confidence, relearning, mixed topics). */
    val onOptions: ((QuizOptions) -> QuizOptions) -> Unit = {},
    val onStart: () -> Unit = {},
    /** Host a group game with these settings. */
    val onPlayTogether: () -> Unit = {},
    /** Use these settings for the next quiz of the group game being hosted. */
    val onQueue: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SetupContent(state: SetupUiState, subtitle: String, actions: SetupActions, forGame: Boolean = false) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(actions.onBack) },
                title = {
                    Column {
                        Text(stringResource(if (forGame) R.string.game_next_quiz_title else R.string.setup_title))
                        Text(
                            subtitle,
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
            Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (state.sessionSize == 0 && !state.isLoading) {
                            stringResource(R.string.setup_no_questions)
                        } else {
                            stringResource(
                                R.string.setup_summary,
                                pluralStringResource(R.plurals.module_questions, state.sessionSize, state.sessionSize),
                                pluralStringResource(R.plurals.setup_topic_count, state.sessionTopics, state.sessionTopics),
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (forGame) {
                        Button(
                            onClick = actions.onQueue,
                            enabled = state.canStart,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_group), contentDescription = null)
                            Text(stringResource(R.string.setup_use_in_lobby), modifier = Modifier.padding(start = 8.dp))
                        }
                        return@Column
                    }
                    Button(
                        onClick = actions.onStart,
                        enabled = state.canStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null)
                        Text(stringResource(R.string.setup_start), modifier = Modifier.padding(start = 8.dp))
                    }
                    OutlinedButton(
                        onClick = actions.onPlayTogether,
                        enabled = state.canStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_group), contentDescription = null)
                        Text(stringResource(R.string.game_play_together), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
    ) { padding ->
        if (state.isLoading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            SectionHeader(stringResource(R.string.setup_length))
            Column(Modifier.selectableGroup()) {
                state.lengths.forEach { option ->
                    LengthRow(option, selected = option.length == state.length, onSelect = { actions.onLength(option.length) })
                    if (option.length == QuizLength.MIXED && state.maxCount > 1) {
                        CountSlider(state, actions)
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeader(stringResource(R.string.setup_topics), Modifier.weight(1f))
                TextButton(onClick = actions.onSelectNone, enabled = state.selectedTopics.isNotEmpty()) {
                    Text(stringResource(R.string.setup_select_none))
                }
                TextButton(onClick = actions.onClearFilters, enabled = state.hasFilters) {
                    Text(stringResource(R.string.setup_clear_filters))
                }
            }
            FlowRow(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.topics.forEach { topic ->
                    val selected = topic.id in state.selectedTopics
                    FilterChip(
                        selected = selected,
                        onClick = { actions.onToggleTopic(topic.id) },
                        label = { Text(stringResource(R.string.setup_topic_chip, topic.name, topic.count)) },
                        leadingIcon = if (selected) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                        } else {
                            null
                        },
                    )
                }
                if (state.demoAskedAvailable) {
                    FilterChip(
                        selected = state.demoAskedOnly,
                        onClick = { actions.onDemoAsked(!state.demoAskedOnly) },
                        label = { Text(stringResource(R.string.setup_demo_asked)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_flag), contentDescription = null) },
                    )
                }
            }

            if (state.categories.isNotEmpty()) {
                SectionHeader(stringResource(R.string.setup_question_kinds), Modifier.padding(top = 16.dp))
                FlowRow(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.categories.forEach { chip ->
                        val selected = chip.category !in state.excludedCategories
                        val name = stringResource(
                            when (chip.category) {
                                QuizCategory.MEMORISATION -> R.string.setup_kind_memorisation
                                QuizCategory.CALCULATION -> R.string.setup_kind_calculation
                                QuizCategory.DIAGRAM -> R.string.setup_kind_diagram
                            },
                        )
                        FilterChip(
                            selected = selected,
                            onClick = { actions.onToggleCategory(chip.category) },
                            label = { Text(stringResource(R.string.setup_topic_chip, name, chip.count)) },
                            leadingIcon = if (selected) {
                                { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .toggleable(value = state.examMode, role = Role.Switch, onValueChange = actions.onExamMode)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.setup_exam_mode), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(if (state.examMode) R.string.setup_exam_mode_on else R.string.setup_exam_mode_off),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = state.examMode, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
            }

            SectionHeader(stringResource(R.string.setup_how_asked), Modifier.padding(top = 8.dp))
            OptionSwitch(R.string.option_recall_first, R.string.option_recall_first_hint, state.options.recallFirst) { on ->
                actions.onOptions { it.copy(recallFirst = on) }
            }
            OptionSwitch(R.string.option_confidence, R.string.option_confidence_hint, state.options.askConfidence) { on ->
                actions.onOptions { it.copy(askConfidence = on) }
            }
            OptionSwitch(R.string.option_relearn, R.string.option_relearn_hint, state.options.relearn) { on ->
                actions.onOptions { it.copy(relearn = on) }
            }
            OptionSwitch(R.string.option_mix, R.string.option_mix_hint, state.options.mixTopics) { on ->
                actions.onOptions { it.copy(mixTopics = on) }
            }
        }
    }
}

/** A switch with a title and a line on what it does. */
@Composable
fun OptionSwitch(title: Int, hint: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
    }
}

/** How many questions, from 1 to every question the filters leave. */
@Composable
private fun CountSlider(state: SetupUiState, actions: SetupActions) {
    val description = stringResource(R.string.length_slider_description)
    Slider(
        value = state.count.toFloat(),
        onValueChange = { actions.onCount(it.roundToInt()) },
        onValueChangeFinished = actions.onCountDone,
        valueRange = 1f..state.maxCount.toFloat(),
        // A stop per question while there are few; beyond that the slider is continuous (rounded).
        steps = if (state.maxCount <= 60) (state.maxCount - 2).coerceAtLeast(0) else 0,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 72.dp, end = 24.dp)
            .semantics { contentDescription = description },
    )
}

@Composable
private fun LengthRow(option: LengthOption, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = option.enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = option.enabled)
        Column(
            Modifier
                .weight(1f)
                .padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Text(
                lengthLabel(option.length),
                style = MaterialTheme.typography.bodyLarge,
                color = if (option.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
            // Why an option is unavailable, under it.
            val hint = when {
                option.enabled -> null
                option.length == QuizLength.WEAK_SPOTS -> R.string.weak_spots_none
                option.length == QuizLength.MARKED_FOR_REVISION -> R.string.marked_none
                option.length == QuizLength.NOT_YET_ANSWERED -> R.string.not_yet_answered_none
                option.length == QuizLength.DUE -> R.string.due_none
                else -> null
            }
            if (hint != null) {
                Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            when {
                option.max != null && option.count != null && option.count >= option.max -> stringResource(R.string.length_all_count, option.max)
                option.max != null && option.count != null -> stringResource(R.string.length_count_of, option.count, option.max)
                option.count != null -> stringResource(R.string.length_count, option.count)
                option.length == QuizLength.EVERYTHING -> stringResource(R.string.length_all)
                option.length == QuizLength.WEAK_SPOTS || option.length == QuizLength.MARKED_FOR_REVISION -> ""
                else -> option.length.questionCount?.let { stringResource(R.string.length_count, it) }.orEmpty()
            },
            style = MaterialTheme.typography.bodyMedium.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun lengthLabel(length: QuizLength): String = stringResource(
    when (length) {
        QuizLength.MIXED -> R.string.length_mixed
        QuizLength.WARM_UP -> R.string.length_warm_up
        QuizLength.BENCH_DEMO -> R.string.length_bench_demo
        QuizLength.FULL_MOCK -> R.string.length_full_mock
        QuizLength.EVERYTHING -> R.string.length_everything
        QuizLength.WEAK_SPOTS -> R.string.length_weak_spots
        QuizLength.MARKED_FOR_REVISION -> R.string.length_marked
        QuizLength.NOT_YET_ANSWERED -> R.string.length_not_yet_answered
        QuizLength.DUE -> R.string.length_due
    },
)
