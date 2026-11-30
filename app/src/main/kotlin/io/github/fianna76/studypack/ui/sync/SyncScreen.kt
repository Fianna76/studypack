package io.github.fianna76.studypack.ui.sync

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader

@Composable
fun SyncScreen(onBack: () -> Unit, viewModel: SyncViewModel = viewModel(factory = SyncViewModel.Factory)) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SyncContent(
        state = state,
        onBack = onBack,
        onEdit = viewModel::edit,
        onSave = viewModel::save,
        onTest = viewModel::testConnection,
        onSyncNow = viewModel::syncNow,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncContent(
    state: SyncUiState,
    onBack: () -> Unit,
    onEdit: ((SyncForm) -> SyncForm) -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    onSyncNow: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sync_title)) },
                navigationIcon = { BackButton(onBack) },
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
            if (!state.loaded) return@Column
            val form = state.form
            Text(stringResource(R.string.sync_intro), style = MaterialTheme.typography.bodyMedium)

            OutlinedTextField(
                value = form.relayUrl,
                onValueChange = { v -> onEdit { it.copy(relayUrl = v) } },
                label = { Text(stringResource(R.string.sync_url)) },
                placeholder = { Text("https://script.google.com/macros/s/…/exec") },
                isError = state.urlLooksWrong,
                supportingText = if (state.urlLooksWrong) ({ Text(stringResource(R.string.sync_url_https)) }) else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            var showToken by rememberSaveable { mutableStateOf(false) }
            OutlinedTextField(
                value = form.token,
                onValueChange = { v -> onEdit { it.copy(token = v) } },
                label = { Text(stringResource(R.string.sync_token)) },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(onClick = { showToken = !showToken }) {
                        Text(stringResource(if (showToken) R.string.sync_token_hide else R.string.sync_token_show))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = form.deviceName,
                onValueChange = { v -> onEdit { it.copy(deviceName = v) } },
                label = { Text(stringResource(R.string.sync_device)) },
                supportingText = { Text(stringResource(R.string.sync_device_help, "devices/${form.deviceName.ifBlank { "…" }}/progress.json")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow(stringResource(R.string.sync_enabled), form.enabled) { v -> onEdit { it.copy(enabled = v) } }
            SwitchRow(stringResource(R.string.sync_wifi_only), form.wifiOnly) { v -> onEdit { it.copy(wifiOnly = v) } }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onSave, enabled = state.dirty && !state.urlLooksWrong) { Text(stringResource(R.string.sync_save)) }
                OutlinedButton(onClick = onTest, enabled = state.canTest) { Text(stringResource(R.string.sync_test)) }
            }
            when (val test = state.test) {
                null -> Unit
                ConnectionTest.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.sync_testing), modifier = Modifier.padding(start = 8.dp))
                }
                is ConnectionTest.Connected -> Text(
                    stringResource(R.string.sync_connected, test.folder),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                is ConnectionTest.Failed -> Text(test.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            SectionHeader(stringResource(R.string.sync_status))
            val saved = state.saved
            Text(
                text = when {
                    state.running -> stringResource(R.string.sync_running)
                    saved.lastSyncAt == null -> stringResource(R.string.sync_never)
                    else -> stringResource(
                        R.string.sync_last,
                        DateUtils.getRelativeTimeSpanString(saved.lastSyncAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                        saved.lastResult.orEmpty(),
                    )
                },
                color = if (saved.lastFailed && !state.running) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!saved.isActive) {
                Text(stringResource(R.string.sync_off_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = onSyncNow, enabled = saved.isActive && !state.running) { Text(stringResource(R.string.sync_now)) }

            if (state.problems.isNotEmpty()) {
                SectionHeader(stringResource(R.string.sync_problems))
                state.problems.forEach { file ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(file.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            file.lastError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (file.waiting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}
