package io.github.fianna76.studypack.ui.alarm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.alarm.ActiveAlarm
import io.github.fianna76.studypack.alarm.AlarmScheduler
import io.github.fianna76.studypack.alarm.AlarmSource
import io.github.fianna76.studypack.alarm.AlarmStore
import io.github.fianna76.studypack.alarm.GuardSettings
import io.github.fianna76.studypack.alarm.QuizAlarm
import io.github.fianna76.studypack.data.PackChoice
import io.github.fianna76.studypack.reels.ReelsSettings
import io.github.fianna76.studypack.reels.ReelsStore
import io.github.fianna76.studypack.reels.ReelsUsage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AlarmsUiState(
    val loaded: Boolean = false,
    val alarms: List<QuizAlarm> = emptyList(),
    val guard: GuardSettings = GuardSettings(),
    /** The alarm ringing now, if any (the screen offers to go back to its questions). */
    val active: ActiveAlarm? = null,
    val packs: List<PackChoice> = emptyList(),
    /** The Instagram Reels lock. */
    val reels: ReelsSettings = ReelsSettings(),
    /** Reels watched so far (on the day it says; an older day counts as none today). */
    val reelsUsage: ReelsUsage = ReelsUsage(),
    /** Looser Reels settings saved today, which start tomorrow. */
    val reelsPending: ReelsSettings? = null,
)

class AlarmsViewModel(
    private val store: AlarmStore,
    private val scheduler: AlarmScheduler,
    packs: Flow<List<PackChoice>>,
    private val reelsStore: ReelsStore? = null,
) : ViewModel() {

    private val reels: Flow<Triple<ReelsSettings, ReelsUsage, ReelsSettings?>> =
        reelsStore?.let { combine(it.settings, it.usage, it.pending) { settings, usage, pending -> Triple(settings, usage, pending?.settings) } }
            ?: flowOf(Triple(ReelsSettings(), ReelsUsage(), null))

    val uiState: StateFlow<AlarmsUiState> = combine(store.alarms, store.guard, store.active, packs, reels) { alarms, guard, active, packs, reels ->
        AlarmsUiState(loaded = true, alarms = alarms, guard = guard, active = active, packs = packs, reels = reels.first, reelsUsage = reels.second, reelsPending = reels.third)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlarmsUiState())

    fun setReels(change: (ReelsSettings) -> ReelsSettings) {
        val store = reelsStore ?: return
        viewModelScope.launch { store.saveSettings(change(store.currentSettings())) }
    }

    /** Keeps today's Reels settings for tomorrow too (drops the looser ones waiting). */
    fun cancelReelsPending() {
        val store = reelsStore ?: return
        viewModelScope.launch { store.cancelPending() }
    }

    fun setEnabled(alarm: QuizAlarm, enabled: Boolean) {
        viewModelScope.launch {
            store.setEnabled(alarm.id, enabled)
            scheduler.schedule(alarm.copy(enabled = enabled))
        }
    }

    fun setGuard(change: (GuardSettings) -> GuardSettings) {
        viewModelScope.launch {
            val guard = change(store.currentGuard())
            store.saveGuard(guard)
            // Rings shortly after the phone's next alarm from another app (or stops doing so).
            scheduler.scheduleGuard(guard)
        }
    }

    /** Rings straight away with [alarm]'s rules (the guard's when `null`), to see what it is like. */
    fun tryNow(alarm: QuizAlarm?, label: String) {
        scheduler.ringNow(AlarmSource.Test(alarm?.id), alarm?.label?.ifBlank { null } ?: label)
    }

    /** Puts every alarm back into Android's schedule (after a permission was granted). */
    fun reschedule() {
        viewModelScope.launch { scheduler.rescheduleAll() }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                AlarmsViewModel(container.alarmStore, container.alarmScheduler, container.repository.observeAllPacks(), container.reelsStore)
            }
        }
    }
}
