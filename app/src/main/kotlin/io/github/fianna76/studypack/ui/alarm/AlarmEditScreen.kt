package io.github.fianna76.studypack.ui.alarm

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.alarm.ChallengeRules
import io.github.fianna76.studypack.data.PackChoice
import io.github.fianna76.studypack.reels.ReelsSettings
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.ConfirmDelete
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.navigation.AlarmEditRoute
import io.github.fianna76.studypack.ui.theme.tabular
import java.time.format.TextStyle

@Composable
fun AlarmEditScreen(
    route: AlarmEditRoute,
    onDone: () -> Unit,
    viewModel: AlarmEditViewModel = viewModel(factory = AlarmEditViewModel.factory(route)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) { if (state.done) onDone() }
    AlarmEditContent(
        state = state,
        actions = AlarmEditActions(
            onBack = onDone,
            onEdit = viewModel::edit,
            onEditRules = viewModel::editRules,
            onTogglePack = viewModel::togglePack,
            onToggleModule = viewModel::toggleModule,
            onAllPacks = viewModel::allPacks,
            onSave = viewModel::save,
            onDelete = viewModel::delete,
        ),
    )
}

class AlarmEditActions(
    val onBack: () -> Unit = {},
    val onEdit: ((AlarmForm) -> AlarmForm) -> Unit = {},
    val onEditRules: ((ChallengeRules) -> ChallengeRules) -> Unit = {},
    val onTogglePack: (String) -> Unit = {},
    val onToggleModule: (String) -> Unit = {},
    val onAllPacks: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onDelete: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmEditContent(state: AlarmEditUiState, actions: AlarmEditActions) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                state.reels -> R.string.reels_rules
                                state.guard -> R.string.alarms_guard_rules
                                state.existing -> R.string.alarm_edit_title
                                else -> R.string.alarm_new_title
                            },
                        ),
                    )
                },
                navigationIcon = { BackButton(actions.onBack) },
                actions = {
                    if (state.existing) {
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.alarm_delete))
                        }
                    }
                    TextButton(onClick = actions.onSave, enabled = state.loaded) { Text(stringResource(R.string.alarm_save)) }
                },
            )
        },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        val form = state.form
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.reels) {
                Text(stringResource(R.string.reels_rules_intro), style = MaterialTheme.typography.bodyMedium)
                SectionHeader(stringResource(R.string.reels_time_section), Modifier.padding(horizontal = 0.dp))
                Stepper(
                    label = pluralStringResource(R.plurals.reels_grace_label, form.graceMinutes, form.graceMinutes),
                    value = form.graceMinutes,
                    min = 0,
                    max = ReelsSettings.MAX_MINUTES,
                    onChange = { v -> actions.onEdit { it.copy(graceMinutes = v) } },
                    step = ::minuteStep,
                )
                Stepper(
                    label = pluralStringResource(R.plurals.reels_interval_label, form.intervalMinutes, form.intervalMinutes),
                    value = form.intervalMinutes,
                    min = 1,
                    max = ReelsSettings.MAX_MINUTES,
                    onChange = { v -> actions.onEdit { it.copy(intervalMinutes = v) } },
                    step = ::minuteStep,
                )
                Text(
                    stringResource(R.string.reels_time_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
            } else if (!state.guard) {
                TimeField(form.hour, form.minute) { h, m -> actions.onEdit { it.copy(hour = h, minute = m) } }
                DayChips(form.days) { days -> actions.onEdit { it.copy(days = days) } }
                OutlinedTextField(
                    value = form.label,
                    onValueChange = { v -> actions.onEdit { it.copy(label = v.take(LABEL_LIMIT)) } },
                    label = { Text(stringResource(R.string.alarm_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                HorizontalDivider()
            } else {
                Text(stringResource(R.string.alarms_guard_rules_intro), style = MaterialTheme.typography.bodyMedium)
            }
            RulesEditor(form.rules, state.packs, actions, reels = state.reels)
            if (state.reels) ReelsHabitEditor(form, actions)
            if (!state.reels) {
                HorizontalDivider()
                SoundPicker(
                    sound = form.sound,
                    hint = stringResource(if (state.guard) R.string.alarm_sound_guard_hint else R.string.alarm_sound_hint),
                    onChange = { sound -> actions.onEdit { it.copy(sound = sound) } },
                )
            }
        }
    }
    if (confirmDelete) {
        ConfirmDelete(
            title = stringResource(R.string.alarm_delete_title),
            body = stringResource(R.string.alarm_delete_body),
            onConfirm = {
                confirmDelete = false
                actions.onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeField(hour: Int, minute: Int, onChange: (Int, Int) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(R.string.alarm_time)
    Text(
        timeText(hour, minute),
        style = MaterialTheme.typography.displayLarge.tabular,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = label) { picking = true }
            .padding(vertical = 8.dp),
    )
    if (picking) {
        val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
        val picker = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = is24Hour)
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(label) },
            text = { TimePicker(state = picker) },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    onChange(picker.hour, picker.minute)
                }) { Text(stringResource(R.string.alarm_ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.alarm_cancel)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayChips(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.alarm_repeat, daysText(days)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            localeWeek().forEach { day ->
                val selected = day.value in days
                val full = dayName(day, TextStyle.FULL)
                FilterChip(
                    selected = selected,
                    onClick = { onChange(if (selected) days - day.value else days + day.value) },
                    label = { Text(dayName(day, TextStyle.SHORT)) },
                    modifier = Modifier.semantics { contentDescription = full },
                )
            }
        }
    }
}

@Composable
private fun RulesEditor(rules: ChallengeRules, packs: List<PackChoice>, actions: AlarmEditActions, reels: Boolean = false) {
    SectionHeader(stringResource(if (reels) R.string.reels_unlock_section else R.string.alarm_turn_off_section), Modifier.padding(horizontal = 0.dp))
    Stepper(
        label = pluralStringResource(R.plurals.alarm_required_right, rules.requiredCorrect, rules.requiredCorrect),
        value = rules.requiredCorrect,
        min = 1,
        onChange = { v -> actions.onEditRules { it.copy(requiredCorrect = v) } },
    )
    SwitchRow(
        label = stringResource(if (reels) R.string.reels_wrong_switch else R.string.alarm_wrong_switch),
        checked = rules.maxWrong > 0,
        onChange = { on -> actions.onEditRules { it.copy(maxWrong = if (on) DEFAULT_MAX_WRONG else 0) } },
    )
    if (rules.maxWrong > 0) {
        Stepper(
            label = pluralStringResource(R.plurals.alarm_max_wrong, rules.maxWrong, rules.maxWrong),
            value = rules.maxWrong,
            min = 1,
            onChange = { v -> actions.onEditRules { it.copy(maxWrong = v) } },
        )
    }
    Text(
        stringResource(
            when {
                reels -> if (rules.maxWrong > 0) R.string.reels_rules_hint_wrong else R.string.reels_rules_hint
                rules.maxWrong > 0 -> R.string.alarm_rules_hint_wrong
                else -> R.string.alarm_rules_hint
            },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    SectionHeader(stringResource(R.string.alarm_packs_section), Modifier.padding(horizontal = 0.dp))
    if (packs.isEmpty()) {
        Text(stringResource(R.string.alarm_no_packs), style = MaterialTheme.typography.bodyMedium)
        return
    }
    CheckRow(
        label = stringResource(R.string.alarm_all_packs),
        detail = pluralStringResource(R.plurals.module_questions, packs.sumOf { it.questionCount }, packs.sumOf { it.questionCount }),
        state = if (rules.packIds.isEmpty()) ToggleableState.On else ToggleableState.Off,
        onClick = actions.onAllPacks,
    )
    packs.groupBy { it.moduleCode }.forEach { (module, inModule) ->
        val picked = inModule.count { it.id in rules.packIds }
        CheckRow(
            label = module,
            detail = null,
            state = when (picked) {
                0 -> ToggleableState.Off
                inModule.size -> ToggleableState.On
                else -> ToggleableState.Indeterminate
            },
            onClick = { actions.onToggleModule(module) },
            bold = true,
        )
        inModule.forEach { pack ->
            CheckRow(
                label = pack.title,
                detail = pluralStringResource(R.plurals.module_questions, pack.questionCount, pack.questionCount),
                state = if (pack.id in rules.packIds) ToggleableState.On else ToggleableState.Off,
                onClick = { actions.onTogglePack(pack.id) },
                indent = true,
            )
        }
    }
}

@Composable
private fun Stepper(
    label: String,
    value: Int,
    min: Int,
    onChange: (Int) -> Unit,
    max: Int = ChallengeRules.MAX_COUNT,
    /** The next value up (or down): one at a time unless given. */
    step: (value: Int, up: Boolean) -> Int = { v, up -> if (up) v + 1 else v - 1 },
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { onChange(step(value, false).coerceIn(min, max)) }, enabled = value > min) {
            Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.alarm_fewer))
        }
        Text(
            value.toString(),
            style = MaterialTheme.typography.titleLarge.tabular,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        OutlinedButton(onClick = { onChange(step(value, true).coerceIn(min, max)) }, enabled = value < max) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.alarm_more))
        }
    }
}

@Composable
private fun CheckRow(label: String, detail: String?, state: ToggleableState, onClick: () -> Unit, indent: Boolean = false, bold: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = state == ToggleableState.On, role = Role.Checkbox, onValueChange = { onClick() })
            .padding(start = if (indent) 24.dp else 0.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state == ToggleableState.Indeterminate) {
            TriStateCheckbox(state = state, onClick = null)
        } else {
            Checkbox(checked = state == ToggleableState.On, onCheckedChange = null)
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (bold) FontWeight.Bold else null)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Minutes go up one at a time to 10, then five at a time. */
private fun minuteStep(value: Int, up: Boolean): Int = when {
    up -> if (value < 10) value + 1 else value + 5
    else -> if (value <= 10) value - 1 else value - 5
}

private const val LABEL_LIMIT = 60
private const val DEFAULT_MAX_WRONG = 5

/** The Reels lock's habit-breaking parts: the pause, the rising cost of unlocking, the cooldown and format rotation. */
@Composable
private fun ReelsHabitEditor(form: AlarmForm, actions: AlarmEditActions) {
    HorizontalDivider()
    SectionHeader(stringResource(R.string.reels_habit_section), Modifier.padding(horizontal = 0.dp))
    SwitchRow(
        label = stringResource(R.string.reels_pause_switch),
        checked = form.pauseEnabled,
        onChange = { on -> actions.onEdit { it.copy(pauseEnabled = on) } },
    )
    if (form.pauseEnabled) {
        Stepper(
            label = pluralStringResource(R.plurals.reels_pause_seconds, form.pauseSeconds, form.pauseSeconds),
            value = form.pauseSeconds,
            min = 3,
            max = 30,
            onChange = { v -> actions.onEdit { it.copy(pauseSeconds = v) } },
        )
    }
    Text(stringResource(R.string.reels_pause_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Stepper(
        label = pluralStringResource(R.plurals.reels_extra_label, form.extraPerUnlock, form.extraPerUnlock),
        value = form.extraPerUnlock,
        min = 0,
        max = 10,
        onChange = { v -> actions.onEdit { it.copy(extraPerUnlock = v) } },
    )
    Stepper(
        label = if (form.cooldownMinutes == 0) {
            stringResource(R.string.reels_cooldown_none)
        } else {
            pluralStringResource(R.plurals.reels_cooldown_label, form.cooldownMinutes, form.cooldownMinutes)
        },
        value = form.cooldownMinutes,
        min = 0,
        max = ReelsSettings.MAX_MINUTES,
        onChange = { v -> actions.onEdit { it.copy(cooldownMinutes = v) } },
        step = ::minuteStep,
    )
    Text(stringResource(R.string.reels_cost_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SwitchRow(
        label = stringResource(R.string.reels_rotate_switch),
        checked = form.rotateFormats,
        onChange = { on -> actions.onEdit { it.copy(rotateFormats = on) } },
    )
    Text(stringResource(R.string.reels_rotate_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.reels_tomorrow_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
}
