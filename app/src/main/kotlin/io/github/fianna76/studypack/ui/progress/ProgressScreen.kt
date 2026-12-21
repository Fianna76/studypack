package io.github.fianna76.studypack.ui.progress

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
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
import io.github.fianna76.studypack.data.QuizContent
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.quiz.Calibration
import io.github.fianna76.studypack.quiz.Mastery
import io.github.fianna76.studypack.quiz.MasteryCounts
import io.github.fianna76.studypack.quiz.SessionBuilder
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.quiz.CalibrationRows
import io.github.fianna76.studypack.ui.theme.StudyTheme
import io.github.fianna76.studypack.ui.theme.tabular
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TopicMastery(val id: String, val name: String, val counts: MasteryCounts, val due: Int)

data class ProgressUiState(
    val loading: Boolean = true,
    val overall: MasteryCounts = MasteryCounts(emptyMap()),
    val topics: List<TopicMastery> = emptyList(),
    val due: Int = 0,
    val calibration: Calibration = Calibration(emptyMap(), emptyMap()),
    val packIds: List<String> = emptyList(),
)

/** A module's progress: how well each topic is known (mastery), what is due for review, and confidence calibration. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProgressViewModel(
    private val moduleCode: String,
    private val repository: StudyRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val content = MutableStateFlow<Pair<List<String>, QuizContent>?>(null)

    init {
        viewModelScope.launch {
            val ids = repository.packIdsInModule(moduleCode)
            content.value = ids to repository.quizContent(ids)
        }
    }

    val uiState: StateFlow<ProgressUiState> = content.filterNotNull().flatMapLatest { (ids, content) ->
        if (ids.isEmpty()) emptyFlow() else combine(repository.observeHistory(ids), repository.observeCalibration(ids)) { history, calibration ->
            val now = clock()
            ProgressUiState(
                loading = false,
                overall = MasteryCounts.of(content.questions, history),
                topics = content.topics.map { topic ->
                    val questions = content.questions.filter { it.topicId == topic.id }
                    TopicMastery(topic.id, topic.name, MasteryCounts.of(questions, history), SessionBuilder.dueCount(questions, history, now))
                }.filter { it.counts.total > 0 }.sortedBy { it.counts.percent },
                due = SessionBuilder.dueCount(content.questions, history, now),
                calibration = calibration,
                packIds = ids,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProgressUiState())

    companion object {
        fun factory(moduleCode: String): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                ProgressViewModel(moduleCode, container.repository)
            }
        }
    }
}

@Composable
fun ProgressScreen(
    moduleCode: String,
    onBack: () -> Unit,
    onReview: (packIds: List<String>) -> Unit,
    viewModel: ProgressViewModel = viewModel(factory = ProgressViewModel.factory(moduleCode)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ProgressContent(moduleCode, state, onBack) { onReview(state.packIds) }
}

@Composable
fun masteryColor(level: Mastery): Color {
    val colors = StudyTheme.colors
    return when (level) {
        Mastery.NOT_STARTED -> MaterialTheme.colorScheme.surfaceContainerHighest
        Mastery.ATTEMPTED -> colors.wrong.copy(alpha = 0.7f)
        Mastery.FAMILIAR -> colors.sayItBorder
        Mastery.PROFICIENT -> colors.right.copy(alpha = 0.6f)
        Mastery.MASTERED -> colors.right
    }
}

@Composable
fun masteryLabel(level: Mastery): String = stringResource(
    when (level) {
        Mastery.NOT_STARTED -> R.string.mastery_not_started
        Mastery.ATTEMPTED -> R.string.mastery_attempted
        Mastery.FAMILIAR -> R.string.mastery_familiar
        Mastery.PROFICIENT -> R.string.mastery_proficient
        Mastery.MASTERED -> R.string.mastery_mastered
    },
)

/** A bar split by how many questions are at each mastery level, weakest on the left. */
@Composable
fun MasteryBar(counts: MasteryCounts, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (counts.total == 0) return@Row
        Mastery.entries.forEach { level ->
            val n = counts.count(level)
            if (n > 0) Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(masteryColor(level)))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressContent(moduleCode: String, state: ProgressUiState, onBack: () -> Unit, onReview: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(onBack) },
                title = {
                    Column {
                        Text(stringResource(R.string.progress_title))
                        Text(moduleCode, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        },
    ) { padding ->
        if (state.loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.progress_mastery_percent, state.overall.percent),
                        style = MaterialTheme.typography.headlineMedium.tabular,
                    )
                    MasteryBar(state.overall)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Mastery.entries.forEach { level ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(masteryColor(level)))
                                Text(
                                    " ${state.overall.count(level)}",
                                    style = MaterialTheme.typography.bodySmall.tabular,
                                )
                            }
                        }
                    }
                    Text(
                        stringResource(R.string.progress_levels_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (state.due > 0) pluralStringResource(R.plurals.progress_due, state.due, state.due) else stringResource(R.string.progress_none_due),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (state.due > 0) Button(onClick = onReview) { Text(stringResource(R.string.progress_review_now)) }
                }
            }
            item { SectionHeader(stringResource(R.string.progress_by_topic)) }
            items(state.topics, key = { it.id }) { topic ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(topic.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(
                            stringResource(R.string.progress_topic_row, masteryLabel(topic.counts.level), topic.counts.percent),
                            style = MaterialTheme.typography.bodyMedium.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MasteryBar(topic.counts, Modifier.padding(top = 4.dp))
                    if (topic.due > 0) {
                        Text(
                            pluralStringResource(R.plurals.progress_due, topic.due, topic.due),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item { SectionHeader(stringResource(R.string.results_calibration), Modifier.padding(top = 8.dp)) }
            item {
                if (state.calibration.isEmpty) {
                    Text(
                        stringResource(R.string.progress_no_calibration),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else {
                    CalibrationRows(state.calibration)
                }
            }
        }
    }
}
