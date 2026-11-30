package io.github.fianna76.studypack.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.data.db.SyncFileEntity
import io.github.fianna76.studypack.sync.DriveRelay
import io.github.fianna76.studypack.sync.SyncConfig
import io.github.fianna76.studypack.sync.SyncEngine
import io.github.fianna76.studypack.sync.SyncRemote
import io.github.fianna76.studypack.sync.SyncScheduler
import io.github.fianna76.studypack.sync.SyncSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** The form as typed, before it is saved. */
data class SyncForm(
    val relayUrl: String = "",
    val token: String = "",
    val deviceName: String = "",
    val wifiOnly: Boolean = true,
    val enabled: Boolean = false,
)

sealed interface ConnectionTest {
    data object Running : ConnectionTest
    data class Connected(val folder: String) : ConnectionTest
    data class Failed(val message: String) : ConnectionTest
}

data class SyncUiState(
    val loaded: Boolean = false,
    val form: SyncForm = SyncForm(),
    /** The form differs from what is saved. */
    val dirty: Boolean = false,
    val saved: SyncConfig = SyncConfig(),
    val test: ConnectionTest? = null,
    val running: Boolean = false,
    val problems: List<SyncFileEntity> = emptyList(),
) {
    val urlLooksWrong get() = form.relayUrl.isNotBlank() && !form.relayUrl.trim().startsWith("https://")
    val canTest get() = form.relayUrl.isNotBlank() && form.token.isNotBlank() && !urlLooksWrong && test != ConnectionTest.Running
}

class SyncViewModel(
    private val settings: SyncSettings,
    private val scheduler: SyncScheduler,
    problems: Flow<List<SyncFileEntity>>,
    private val remoteFor: (url: String, token: String) -> SyncRemote = { url, token -> DriveRelay(url, token) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val form = MutableStateFlow<SyncForm?>(null)
    private val test = MutableStateFlow<ConnectionTest?>(null)

    val uiState: StateFlow<SyncUiState> = combine(settings.config, form, test, scheduler.running, problems) { saved, typed, test, running, problems ->
        val current = typed ?: saved.toForm()
        SyncUiState(
            loaded = true,
            form = current,
            dirty = current != saved.toForm(),
            saved = saved,
            test = test,
            running = running,
            problems = problems,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncUiState())

    /** Applies a change to the form (synchronously, so typing never lags behind the text field). */
    fun edit(change: (SyncForm) -> SyncForm) {
        form.value = change(form.value ?: uiState.value.form)
        test.value = null
    }

    /** Saves the form; with sync on, syncs straight away so the settings are tried at once. */
    fun save() {
        val typed = form.value ?: return
        viewModelScope.launch {
            settings.save(typed.relayUrl, typed.token, typed.deviceName, typed.wifiOnly, typed.enabled)
            form.value = null
            if (settings.current().isActive) scheduler.syncNow()
        }
    }

    /** Pings the relay with the URL and token as typed (saved or not). */
    fun testConnection() {
        val current = uiState.value.form
        test.value = ConnectionTest.Running
        viewModelScope.launch {
            test.value = try {
                ConnectionTest.Connected(withContext(io) { remoteFor(current.relayUrl.trim(), current.token.trim()).ping() })
            } catch (e: IOException) {
                ConnectionTest.Failed(SyncEngine.describe(e))
            } catch (e: IllegalArgumentException) {
                ConnectionTest.Failed(SyncEngine.describe(e))
            }
        }
    }

    fun syncNow() = scheduler.syncNow()

    private fun SyncConfig.toForm() = SyncForm(relayUrl, token, deviceName, wifiOnly, enabled)

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                SyncViewModel(container.syncSettings, container.syncScheduler, container.observeSyncProblems())
            }
        }
    }
}
