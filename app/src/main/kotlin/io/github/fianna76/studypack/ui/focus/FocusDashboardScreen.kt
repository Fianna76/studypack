package io.github.fianna76.studypack.ui.focus

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.data.db.FocusDao
import io.github.fianna76.studypack.focus.FocusStats
import io.github.fianna76.studypack.focus.FocusSummary
import io.github.fianna76.studypack.focus.Share
import io.github.fianna76.studypack.reels.ReelsStore
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.theme.tabular
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle

/** The focus dashboard's numbers: the last week of focus blocks, check-ins, Reels and gate questions. */
class FocusDashboardViewModel(
    dao: FocusDao,
    repository: StudyRepository,
    reels: ReelsStore,
    clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone).toEpochDay()

    /** Blocks and answers from the last 60 days: the week for most numbers, all of it for the sound experiment. */
    private val since = clock() - 60L * 86_400_000L

    val summary: StateFlow<FocusSummary?> = combine(
        dao.observeSince(since),
        repository.observeAnswersSince(since),
        combine(reels.history, reels.usage) { history, usage -> history + usage.toDay() },
    ) { blocks, answers, reelsDays ->
        FocusStats.summarize(blocks, answers, reelsDays, today) { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toEpochDay() }
    }.stateIn<FocusSummary?>(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val firstDay: LocalDate = LocalDate.ofEpochDay(today - FocusStats.DAYS + 1)

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                FocusDashboardViewModel(container.focusDao, container.repository, container.reelsStore)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FocusDashboardScreen(onBack: () -> Unit, viewModel: FocusDashboardViewModel = viewModel(factory = FocusDashboardViewModel.Factory)) {
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(navigationIcon = { BackButton(onBack) }, title = { Text(stringResource(R.string.focus_dashboard)) })
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            summary?.let { FocusDashboardContent(it, viewModel.firstDay) }
        }
    }
}

@Composable
fun FocusDashboardContent(summary: FocusSummary, firstDay: LocalDate) {
    SectionHeader(stringResource(R.string.dash_week))
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.dash_focused, summary.totalMinutes / 60, summary.totalMinutes % 60, summary.blocks),
            style = MaterialTheme.typography.headlineSmall.tabular,
        )
        DayBars(summary.minutesByDay, firstDay)
        if (!summary.finished.isEmpty) Stat(stringResource(R.string.dash_finished), summary.finished)
    }

    SectionHeader(stringResource(R.string.dash_attention), Modifier.padding(top = 8.dp))
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (summary.onTask.isEmpty) {
            Hint(stringResource(R.string.dash_no_probes))
        } else {
            Stat(stringResource(R.string.dash_on_task), summary.onTask)
            Text(
                stringResource(R.string.dash_off_task, summary.zonedOut, summary.phone),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    SectionHeader(stringResource(R.string.dash_reels), Modifier.padding(top = 8.dp))
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.dash_reels_minutes, summary.reelsMinutes), style = MaterialTheme.typography.bodyLarge.tabular)
        Text(
            stringResource(R.string.dash_reels_attempts, summary.reelsAttempts, summary.reelsClosed, summary.reelsContinued),
            style = MaterialTheme.typography.bodyMedium.tabular,
        )
        Text(stringResource(R.string.dash_reels_unlocks, summary.reelsUnlocks), style = MaterialTheme.typography.bodyMedium.tabular)
        if (!summary.gateAnswers.isEmpty) Stat(stringResource(R.string.dash_gate_answers), summary.gateAnswers)
    }

    SectionHeader(stringResource(R.string.dash_experiment), Modifier.padding(top = 8.dp))
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (summary.experiment.isEmpty()) {
            Hint(stringResource(R.string.dash_experiment_off))
        } else {
            summary.experiment.forEach { arm ->
                Column {
                    Text(
                        stringResource(R.string.dash_arm, soundLabel(arm.sound), arm.blocks, arm.minutes),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!arm.onTask.isEmpty) Stat(stringResource(R.string.dash_on_task), arm.onTask)
                    if (!arm.finished.isEmpty) Stat(stringResource(R.string.dash_finished), arm.finished)
                    if (!arm.answers.isEmpty) Stat(stringResource(R.string.dash_answers_during), arm.answers)
                }
            }
            val fewest = summary.experiment.minOf { it.blocks }
            Hint(
                if (summary.experiment.size < 2 || fewest < MIN_BLOCKS_PER_ARM) {
                    stringResource(R.string.dash_experiment_more, MIN_BLOCKS_PER_ARM)
                } else {
                    stringResource(R.string.dash_experiment_caveat)
                },
            )
        }
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun Stat(label: String, share: Share) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.dash_share, share.hits, share.total, share.percent), style = MaterialTheme.typography.bodyMedium.tabular)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Minutes focused each day, as bars with the day's initial under each. */
@Composable
private fun DayBars(minutes: List<Int>, firstDay: LocalDate) {
    val most = (minutes.maxOrNull() ?: 0).coerceAtLeast(30)
    val locale = LocalConfiguration.current.locales[0]
    Row(Modifier.fillMaxWidth().height(96.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        minutes.forEachIndexed { i, m ->
            val day = firstDay.plusDays(i.toLong())
            val name = day.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            val description = stringResource(R.string.dash_day_bar, name, m)
            Column(
                Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = description },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight((m.toFloat() / most).coerceIn(0.02f, 1f))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(if (m > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                }
                Text(name.take(2), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private const val MIN_BLOCKS_PER_ARM = 8
