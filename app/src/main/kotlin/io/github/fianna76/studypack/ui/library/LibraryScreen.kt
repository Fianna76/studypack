package io.github.fianna76.studypack.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.data.ModuleSummary
import io.github.fianna76.studypack.ui.components.ConfirmDeleteModule
import io.github.fianna76.studypack.ui.components.EmptyState
import io.github.fianna76.studypack.ui.theme.tabular

/** MIME types offered by the picker. Cloud drives often label .json files as plain text or binary. */
internal val IMPORT_MIME_TYPES = arrayOf("application/json", "application/pdf", "application/octet-stream", "text/plain")

@Composable
fun LibraryScreen(
    onOpenModule: (String) -> Unit,
    onOpenSync: () -> Unit = {},
    onOpenAlarms: () -> Unit = {},
    onOpenFocus: () -> Unit = {},
    /** Plays someone else's group game, in the app, at this address. */
    onJoinGame: (String) -> Unit = {},
    viewModel: LibraryViewModel = viewModel(factory = LibraryViewModel.Factory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? io.github.fianna76.studypack.StudyPackApplication
    val relayFlow = androidx.compose.runtime.remember(app) { app?.container?.gameSettings?.relay ?: kotlinx.coroutines.flow.flowOf(null) }
    val relay by relayFlow.collectAsStateWithLifecycle(null)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.import(uris)
    }
    LibraryContent(
        state = state,
        onOpenModule = onOpenModule,
        onImport = { picker.launch(IMPORT_MIME_TYPES) },
        onLoadSample = viewModel::loadSample,
        onDeleteModule = viewModel::deleteModule,
        onOpenSync = onOpenSync,
        onOpenAlarms = onOpenAlarms,
        onOpenFocus = onOpenFocus,
        joinRelay = relay,
        onJoinGame = onJoinGame,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryContent(
    state: LibraryUiState,
    onOpenModule: (String) -> Unit,
    onImport: () -> Unit,
    onLoadSample: () -> Unit,
    onDeleteModule: (String) -> Unit = {},
    onOpenSync: () -> Unit = {},
    onOpenAlarms: () -> Unit = {},
    onOpenFocus: () -> Unit = {},
    joinRelay: String? = null,
    onJoinGame: (String) -> Unit = {},
) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var joining by rememberSaveable { mutableStateOf(false) }
    if (joining) {
        io.github.fianna76.studypack.ui.game.JoinGameDialog(
            onJoin = { url ->
                joining = false
                onJoinGame(url)
            },
            onDismiss = { joining = false },
            relay = joinRelay,
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    var menu by remember { mutableStateOf(false) }
                    IconButton(onClick = onOpenFocus) {
                        Icon(painterResource(R.drawable.ic_hourglass), contentDescription = stringResource(R.string.focus_title))
                    }
                    IconButton(onClick = onOpenAlarms) {
                        Icon(painterResource(R.drawable.ic_alarm), contentDescription = stringResource(R.string.alarms_title))
                    }
                    IconButton(onClick = { menu = true }) {
                        Icon(painterResource(R.drawable.ic_more_vert), contentDescription = stringResource(R.string.more_options))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_load_sample)) },
                            onClick = {
                                menu = false
                                onLoadSample()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sync_title)) },
                            onClick = {
                                menu = false
                                onOpenSync()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.game_join_a_game)) },
                            onClick = {
                                menu = false
                                joining = true
                            },
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onImport,
                icon = { Icon(painterResource(R.drawable.ic_upload_file), contentDescription = null) },
                text = { Text(stringResource(R.string.library_import)) },
            )
        },
    ) { padding ->
        when {
            state.isLoading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            state.modules.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = R.drawable.ic_quiz,
                    title = stringResource(R.string.library_empty_title),
                    body = stringResource(R.string.library_empty_body),
                ) {
                    FilledTonalButton(onClick = onLoadSample) { Text(stringResource(R.string.library_load_sample)) }
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 88.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.modules, key = { it.code }) { module ->
                    ModuleCard(module, onClick = { onOpenModule(module.code) }, onDelete = { deleting = module.code })
                }
            }
        }
    }

    state.modules.firstOrNull { it.code == deleting }?.let { module ->
        ConfirmDeleteModule(
            moduleCode = module.code,
            packCount = module.packCount,
            noteCount = module.noteCount,
            onConfirm = {
                deleting = null
                onDeleteModule(module.code)
            },
            onDismiss = { deleting = null },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModuleCard(module: ModuleSummary, onClick: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val moreLabel = stringResource(R.string.more_options_for, module.code)
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }, onLongClickLabel = moreLabel)
                .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 4.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(module.code, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    module.name ?: module.code,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    moduleCounts(module),
                    style = MaterialTheme.typography.bodyMedium.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                module.lastPercent?.let {
                    Text(
                        stringResource(R.string.last_score, it),
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(painterResource(R.drawable.ic_more_vert), contentDescription = moreLabel)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete_module)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun moduleCounts(module: ModuleSummary): String {
    val separator = stringResource(R.string.module_summary_separator)
    val parts = buildList {
        if (module.packCount > 0) add(pluralStringResource(R.plurals.module_packs, module.packCount, module.packCount))
        if (module.noteCount > 0) add(pluralStringResource(R.plurals.module_notes, module.noteCount, module.noteCount))
        if (module.questionCount > 0) add(pluralStringResource(R.plurals.module_questions, module.questionCount, module.questionCount))
    }
    return parts.joinToString(separator)
}

