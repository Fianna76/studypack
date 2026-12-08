package io.github.fianna76.studypack.ui.game

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
import io.github.fianna76.studypack.data.ModuleSummary
import io.github.fianna76.studypack.data.PackSummary
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** A module and its packs, to pick the next quiz of a group game from. */
data class QuizChoice(val module: ModuleSummary, val packs: List<PackSummary>)

@OptIn(ExperimentalCoroutinesApi::class)
class NextQuizViewModel(repository: StudyRepository) : ViewModel() {
    val choices: StateFlow<List<QuizChoice>?> = repository.observeModules()
        .flatMapLatest { modules ->
            if (modules.isEmpty()) flowOf(emptyList())
            else combine(modules.map { m -> repository.observePacks(m.code).map { QuizChoice(m, it) } }) { it.toList() }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { NextQuizViewModel((this[APPLICATION_KEY] as StudyPackApplication).container.repository) }
        }
    }
}

/**
 * "Play another quiz" in a group game: pick a module (all its packs) or one pack. Its setup screen comes next, and the
 * quiz set up there opens in the same lobby, with everyone still in it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NextQuizScreen(
    onBack: () -> Unit,
    onPick: (moduleCode: String, packId: String?) -> Unit,
    viewModel: NextQuizViewModel = viewModel(factory = NextQuizViewModel.Factory),
) {
    val choices by viewModel.choices.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(onBack) },
                title = { Text(stringResource(R.string.game_next_quiz_title)) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Text(
                    stringResource(R.string.game_next_quiz_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(choices.orEmpty(), key = { it.module.code }) { choice ->
                SectionHeader(choice.module.name?.let { "${choice.module.code} · $it" } ?: choice.module.code)
                if (choice.packs.size > 1) {
                    ChoiceRow(
                        title = stringResource(R.string.game_next_quiz_all_packs),
                        detail = pluralStringResource(R.plurals.module_questions, choice.module.questionCount, choice.module.questionCount),
                        onClick = { onPick(choice.module.code, null) },
                    )
                }
                choice.packs.forEach { pack ->
                    ChoiceRow(
                        title = pack.title,
                        detail = pluralStringResource(R.plurals.module_questions, pack.questionCount, pack.questionCount),
                        onClick = { onPick(choice.module.code, pack.id) },
                    )
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun ChoiceRow(title: String, detail: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
