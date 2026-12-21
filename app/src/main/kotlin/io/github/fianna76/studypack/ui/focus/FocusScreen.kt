@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.fianna76.studypack.ui.focus

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.focus.FocusController
import io.github.fianna76.studypack.focus.FocusPhase
import io.github.fianna76.studypack.focus.FocusRun
import io.github.fianna76.studypack.focus.FocusSettings
import io.github.fianna76.studypack.focus.FocusSound
import io.github.fianna76.studypack.focus.FocusStore
import io.github.fianna76.studypack.focus.FocusTimer
import io.github.fianna76.studypack.focus.ParkedNote
import io.github.fianna76.studypack.focus.ProbeAnswer
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.setup.OptionSwitch
import io.github.fianna76.studypack.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalTime

data class FocusUiState(
    val loading: Boolean = true,
    val settings: FocusSettings = FocusSettings(),
    val run: FocusRun? = null,
    val parked: ParkedNote? = null,
)

/** The Focus screen's state and actions; the timer itself runs in the focus service. */
class FocusViewModel(private val store: FocusStore, private val controller: FocusController) : ViewModel() {

    val uiState: StateFlow<FocusUiState> = combine(store.settings, store.run, store.parked) { settings, run, parked ->
        FocusUiState(loading = false, settings = settings, run = run, parked = parked)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FocusUiState())

    fun setSettings(change: (FocusSettings) -> FocusSettings) {
        viewModelScope.launch { store.saveSettings(change(store.currentSettings())) }
    }

    fun start(task: String, plan: String) = launch { controller.start(task, plan) }
    fun startNext(task: String, plan: String) = launch { controller.startNext(task, plan) }
    fun pause() = launch { controller.pause() }
    fun resume() = launch { controller.resume() }
    fun finishWork() = launch { controller.finishWork() }
    fun review(finished: String?, note: String) = launch { controller.review(finished, note) }
    fun endBreak() = launch { controller.endBreak() }
    fun answerProbe(answer: ProbeAnswer) = launch { controller.answerProbe(answer) }
    fun stop() = launch { controller.stop() }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                FocusViewModel(container.focusStore, container.focusController)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FocusScreen(onBack: () -> Unit, onDashboard: () -> Unit, viewModel: FocusViewModel = viewModel(factory = FocusViewModel.Factory)) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(onBack) },
                title = { Text(stringResource(R.string.focus_title)) },
                actions = { TextButton(onClick = onDashboard) { Text(stringResource(R.string.focus_dashboard)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            if (state.loading) return@Column
            val run = state.run
            when {
                run == null -> FocusSetup(state, viewModel)
                run.phase == FocusPhase.WORK -> FocusWorking(run, now, viewModel)
                run.phase == FocusPhase.REVIEW -> FocusReview(run, viewModel)
                run.phase == FocusPhase.BREAK -> FocusBreak(run, now, viewModel)
                else -> FocusReady(run, viewModel)
            }
        }
    }
}

/** Before a session: what the block is for, the if-then plan, and the settings. */
@Composable
private fun FocusSetup(state: FocusUiState, viewModel: FocusViewModel) {
    val context = LocalContext.current
    val settings = state.settings
    var task by rememberSaveable { mutableStateOf("") }
    var plan by rememberSaveable { mutableStateOf("") }
    var askBedtime by remember { mutableStateOf(false) }
    val start = {
        if (FocusTimer.isPastBedtime(settings.bedtimeMinutes, LocalTime.now())) askBedtime = true else viewModel.start(task, plan)
    }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.parked?.let { parked ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.focus_parked_title), style = MaterialTheme.typography.labelLarge)
                    if (parked.task.isNotBlank()) Text(parked.task, style = MaterialTheme.typography.bodyMedium)
                    Text(parked.note, style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { task = parked.task; plan = parked.plan }) { Text(stringResource(R.string.focus_parked_use)) }
                }
            }
        }
        OutlinedTextField(
            value = task,
            onValueChange = { task = it },
            label = { Text(stringResource(R.string.focus_task_label)) },
            placeholder = { Text(stringResource(R.string.focus_task_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = plan,
            onValueChange = { plan = it },
            label = { Text(stringResource(R.string.focus_plan_label)) },
            placeholder = { Text(stringResource(R.string.focus_plan_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.focus_plan_why), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = start, enabled = task.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.focus_start, settings.workMinutes))
        }
    }

    SectionHeader(stringResource(R.string.focus_length))
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FocusSettings.PRESETS.forEach { (work, rest) ->
            FilterChip(
                selected = settings.workMinutes == work && settings.breakMinutes == rest,
                onClick = { viewModel.setSettings { it.copy(workMinutes = work, breakMinutes = rest) } },
                label = { Text(stringResource(R.string.focus_preset, work, rest)) },
            )
        }
    }
    Text(
        stringResource(R.string.focus_length_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )

    SectionHeader(stringResource(R.string.focus_sound))
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FocusSound.entries.forEach { sound ->
            FilterChip(
                selected = FocusSound.of(settings.sound) == sound,
                onClick = { viewModel.setSettings { it.copy(sound = sound.name) } },
                label = { Text(soundLabel(sound)) },
            )
        }
    }
    if (FocusSound.of(settings.sound) != FocusSound.SILENCE || settings.soundExperiment) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.focus_volume), style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.volume,
                onValueChange = { v -> viewModel.setSettings { it.copy(volume = v) } },
                valueRange = 0f..FocusSettings.MAX_VOLUME,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
    Text(
        stringResource(R.string.focus_sound_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
    OptionSwitch(R.string.focus_experiment, R.string.focus_experiment_hint, settings.soundExperiment) { on ->
        viewModel.setSettings { it.copy(soundExperiment = on) }
    }

    SectionHeader(stringResource(R.string.focus_during))
    OptionSwitch(R.string.focus_probes, R.string.focus_probes_hint, settings.probes) { on ->
        viewModel.setSettings { it.copy(probes = on) }
    }
    val policyGranted = context.getSystemService<NotificationManager>()?.isNotificationPolicyAccessGranted == true
    OptionSwitch(
        R.string.focus_dnd,
        if (policyGranted) R.string.focus_dnd_hint else R.string.focus_dnd_needs_access,
        settings.doNotDisturb && policyGranted,
    ) { on ->
        if (on && !policyGranted) {
            context.openPolicyAccess()
        } else {
            viewModel.setSettings { it.copy(doNotDisturb = on) }
        }
    }
    OptionSwitch(R.string.focus_bedtime, R.string.focus_bedtime_hint, settings.bedtimeMinutes != null) { on ->
        viewModel.setSettings { it.copy(bedtimeMinutes = if (on) 23 * 60 else null) }
    }
    if (settings.bedtimeMinutes != null) {
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BEDTIMES.forEach { minutes ->
                FilterChip(
                    selected = settings.bedtimeMinutes == minutes,
                    onClick = { viewModel.setSettings { it.copy(bedtimeMinutes = minutes) } },
                    label = { Text(clock(minutes)) },
                )
            }
        }
    }
    Spacer(Modifier.height(24.dp))

    if (askBedtime) {
        AlertDialog(
            onDismissRequest = { askBedtime = false },
            title = { Text(stringResource(R.string.focus_bedtime_title)) },
            text = { Text(stringResource(R.string.focus_bedtime_body)) },
            confirmButton = { TextButton(onClick = { askBedtime = false }) { Text(stringResource(R.string.focus_bedtime_stop)) } },
            dismissButton = {
                TextButton(onClick = { askBedtime = false; viewModel.start(task, plan) }) { Text(stringResource(R.string.focus_bedtime_anyway)) }
            },
        )
    }
}

/** A block of work: the countdown, the task and plan, and any check-in waiting. */
@Composable
private fun FocusWorking(run: FocusRun, now: Long, viewModel: FocusViewModel) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.focus_block, run.block), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(countdown(run.remainingMs(now)), style = MaterialTheme.typography.displayLarge.tabular)
        if (run.isPaused) Text(stringResource(R.string.focus_paused), style = MaterialTheme.typography.titleMedium)
        Text(run.task, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (run.plan.isNotBlank()) {
            Text(stringResource(R.string.reels_pause_plan, run.plan), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
        if (FocusSound.of(run.sound) != FocusSound.SILENCE) {
            Text(soundLabel(FocusSound.of(run.sound)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (run.probePending) ProbeCard(viewModel::answerProbe)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (run.isPaused) {
                Button(onClick = viewModel::resume) { Text(stringResource(R.string.focus_resume)) }
            } else {
                OutlinedButton(onClick = viewModel::pause) { Text(stringResource(R.string.focus_pause)) }
            }
            OutlinedButton(onClick = viewModel::finishWork) { Text(stringResource(R.string.focus_finish)) }
        }
        TextButton(onClick = viewModel::stop) { Text(stringResource(R.string.focus_stop)) }
    }
}

/** "Where was your attention just now?" */
@Composable
fun ProbeCard(onAnswer: (ProbeAnswer) -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.focus_probe_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.focus_probe_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onAnswer(ProbeAnswer.ON_TASK) }) { Text(stringResource(R.string.probe_on_task)) }
                OutlinedButton(onClick = { onAnswer(ProbeAnswer.ZONED_OUT) }) { Text(stringResource(R.string.probe_zoned_out)) }
                OutlinedButton(onClick = { onAnswer(ProbeAnswer.PHONE) }) { Text(stringResource(R.string.probe_phone)) }
            }
        }
    }
}

/** The work time is up: did the task get done, and where to pick up next time. */
@Composable
private fun FocusReview(run: FocusRun, viewModel: FocusViewModel) {
    var finished by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.focus_alert_work_done), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.focus_did_you_finish, run.task), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FINISHED.forEach { (value, label) ->
                FilterChip(selected = finished == value, onClick = { finished = value }, label = { Text(stringResource(label)) })
            }
        }
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text(stringResource(R.string.focus_park_label)) },
            placeholder = { Text(stringResource(R.string.focus_park_hint)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        Text(stringResource(R.string.focus_park_why), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { viewModel.review(finished, note) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.focus_start_break, run.breakMinutes))
        }
        TextButton(onClick = viewModel::stop) { Text(stringResource(R.string.focus_stop)) }
    }
}

/** A break: a movement idea and the countdown. */
@Composable
private fun FocusBreak(run: FocusRun, now: Long, viewModel: FocusViewModel) {
    val ideas = stringArrayResource(R.array.focus_break_ideas)
    val idea = ideas[(run.block - 1).mod(ideas.size)]
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.focus_on_break), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(countdown(run.remainingMs(now)), style = MaterialTheme.typography.displayLarge.tabular)
        Text(idea, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(stringResource(R.string.focus_break_hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        OutlinedButton(onClick = viewModel::endBreak) { Text(stringResource(R.string.focus_skip_break)) }
        TextButton(onClick = viewModel::stop) { Text(stringResource(R.string.focus_stop)) }
    }
}

/** The break is over: start the next block when ready. */
@Composable
private fun FocusReady(run: FocusRun, viewModel: FocusViewModel) {
    var task by rememberSaveable { mutableStateOf(run.task) }
    var plan by rememberSaveable { mutableStateOf(run.plan) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.focus_alert_break_done), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(value = task, onValueChange = { task = it }, label = { Text(stringResource(R.string.focus_task_label)) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = plan, onValueChange = { plan = it }, label = { Text(stringResource(R.string.focus_plan_label)) }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { viewModel.startNext(task, plan) }, enabled = task.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.focus_next_block, run.block + 1))
        }
        TextButton(onClick = viewModel::stop) { Text(stringResource(R.string.focus_done_for_now)) }
    }
}

@Composable
fun soundLabel(sound: FocusSound): String = stringResource(
    when (sound) {
        FocusSound.SILENCE -> R.string.sound_silence
        FocusSound.BROWN -> R.string.sound_brown
        FocusSound.PINK -> R.string.sound_pink
        FocusSound.WHITE -> R.string.sound_white
    },
)

private fun countdown(ms: Long): String {
    val seconds = (ms + 999) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun clock(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

private fun Context.openPolicyAccess() {
    runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private val BEDTIMES = listOf(22 * 60, 22 * 60 + 30, 23 * 60, 23 * 60 + 30)

private val FINISHED = listOf("yes" to R.string.focus_finished_yes, "partly" to R.string.focus_finished_partly, "no" to R.string.focus_finished_no)
