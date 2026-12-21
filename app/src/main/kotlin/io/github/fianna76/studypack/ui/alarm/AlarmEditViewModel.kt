package io.github.fianna76.studypack.ui.alarm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.alarm.AlarmScheduler
import io.github.fianna76.studypack.alarm.AlarmSound
import io.github.fianna76.studypack.alarm.AlarmStore
import io.github.fianna76.studypack.alarm.ChallengeRules
import io.github.fianna76.studypack.alarm.QuizAlarm
import io.github.fianna76.studypack.data.PackChoice
import io.github.fianna76.studypack.reels.ReelsSettings
import io.github.fianna76.studypack.reels.ReelsStore
import io.github.fianna76.studypack.ui.navigation.AlarmEditRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The alarm (or the guard's rules) as edited, before it is saved. */
data class AlarmForm(
    val hour: Int = 7,
    val minute: Int = 0,
    val days: Set<Int> = emptySet(),
    val label: String = "",
    val rules: ChallengeRules = ChallengeRules(),
    /** What StudyPack plays (`null`: the phone's default alarm sound). */
    val sound: AlarmSound? = null,
    /** The Reels lock only: free Reels minutes each day. */
    val graceMinutes: Int = ReelsSettings.DEFAULT_GRACE,
    /** The Reels lock only: Reels minutes each round of questions unlocks. */
    val intervalMinutes: Int = ReelsSettings.DEFAULT_INTERVAL,
    /** The Reels lock only: the breathing pause, rising unlock cost, cooldown and format rotation. */
    val pauseEnabled: Boolean = true,
    val pauseSeconds: Int = ReelsSettings.DEFAULT_PAUSE,
    val extraPerUnlock: Int = ReelsSettings.DEFAULT_EXTRA,
    val cooldownMinutes: Int = 0,
    val rotateFormats: Boolean = true,
)

data class AlarmEditUiState(
    val loaded: Boolean = false,
    /** Editing the guard's rules for other apps' alarms (no time, days or label). */
    val guard: Boolean = false,
    /** Editing the Instagram Reels lock (time limits and questions; no time, days, label or sound). */
    val reels: Boolean = false,
    /** An existing alarm (it can be deleted). */
    val existing: Boolean = false,
    val form: AlarmForm = AlarmForm(),
    val packs: List<PackChoice> = emptyList(),
    /** Saved or deleted: the screen closes. */
    val done: Boolean = false,
)

class AlarmEditViewModel(
    private val route: AlarmEditRoute,
    private val store: AlarmStore,
    private val scheduler: AlarmScheduler,
    packs: Flow<List<PackChoice>>,
    private val reelsStore: ReelsStore? = null,
) : ViewModel() {

    private val state = MutableStateFlow(AlarmEditUiState(guard = route.guard, reels = route.reels))

    val uiState: StateFlow<AlarmEditUiState> = combine(state, packs) { state, packs -> state.copy(packs = packs) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlarmEditUiState(guard = route.guard, reels = route.reels))

    private var original: QuizAlarm? = null

    init {
        viewModelScope.launch {
            val form = when {
                route.reels -> (reelsStore?.currentSettings() ?: ReelsSettings()).let {
                    AlarmForm(
                        rules = it.rules,
                        graceMinutes = it.graceMinutes,
                        intervalMinutes = it.intervalMinutes,
                        pauseEnabled = it.pauseEnabled,
                        pauseSeconds = it.pauseSeconds,
                        extraPerUnlock = it.extraPerUnlock,
                        cooldownMinutes = it.cooldownMinutes,
                        rotateFormats = it.rotateFormats,
                    )
                }
                route.guard -> store.currentGuard().let { AlarmForm(rules = it.rules, sound = it.sound) }
                route.alarmId != null -> store.alarm(route.alarmId)?.also { original = it }?.let {
                    AlarmForm(it.hour, it.minute, it.days, it.label, it.rules, it.sound)
                }
                else -> null
            } ?: AlarmForm(rules = store.defaultRules())
            state.update { it.copy(loaded = true, existing = original != null, form = form) }
        }
    }

    fun edit(change: (AlarmForm) -> AlarmForm) {
        state.update { it.copy(form = change(it.form)) }
    }

    fun editRules(change: (ChallengeRules) -> ChallengeRules) = edit { it.copy(rules = change(it.rules).normalized()) }

    /** Picks or drops one pack; no packs picked means every pack. */
    fun togglePack(packId: String) = editRules { rules ->
        rules.copy(packIds = if (packId in rules.packIds) rules.packIds - packId else rules.packIds + packId)
    }

    /** Picks or drops every pack of a module at once. */
    fun toggleModule(moduleCode: String) {
        val inModule = uiState.value.packs.filter { it.moduleCode == moduleCode }.map { it.id }
        editRules { rules ->
            val all = inModule.all { it in rules.packIds }
            rules.copy(packIds = if (all) rules.packIds - inModule.toSet() else (rules.packIds + inModule).distinct())
        }
    }

    fun allPacks() = editRules { it.copy(packIds = emptyList()) }

    fun save() {
        val form = state.value.form
        viewModelScope.launch {
            if (route.reels) {
                reelsStore?.let { store ->
                    // Looser settings wait until tomorrow; the Alarms screen says so.
                    store.saveSettings(
                        store.currentSettings().copy(
                            graceMinutes = form.graceMinutes,
                            intervalMinutes = form.intervalMinutes,
                            rules = form.rules,
                            pauseEnabled = form.pauseEnabled,
                            pauseSeconds = form.pauseSeconds,
                            extraPerUnlock = form.extraPerUnlock,
                            cooldownMinutes = form.cooldownMinutes,
                            rotateFormats = form.rotateFormats,
                        ),
                    )
                }
            } else if (route.guard) {
                store.saveGuard(store.currentGuard().copy(rules = form.rules, sound = form.sound))
            } else {
                val saved = store.save(
                    QuizAlarm(
                        id = original?.id ?: 0,
                        hour = form.hour,
                        minute = form.minute,
                        days = form.days,
                        label = form.label.trim(),
                        // Saving an alarm switches it on: that is nearly always why it was edited.
                        enabled = true,
                        rules = form.rules,
                        sound = form.sound,
                    ),
                )
                scheduler.schedule(saved)
            }
            state.update { it.copy(done = true) }
        }
    }

    fun delete() {
        val alarm = original ?: return
        viewModelScope.launch {
            scheduler.cancel(alarm.id)
            store.delete(alarm.id)
            state.update { it.copy(done = true) }
        }
    }

    companion object {
        fun factory(route: AlarmEditRoute): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as StudyPackApplication).container
                AlarmEditViewModel(route, container.alarmStore, container.alarmScheduler, container.repository.observeAllPacks(), container.reelsStore)
            }
        }
    }
}
