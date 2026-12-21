package io.github.fianna76.studypack.alarm

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException

/** Quiz alarms, the guard for other apps' alarms, and the alarm ringing now, in their own DataStore file. */
class AlarmStore(private val dataStore: DataStore<Preferences>) : ChallengeSource {

    private val prefs: Flow<Preferences> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    /** StudyPack's own alarms, earliest time of day first. */
    val alarms: Flow<List<QuizAlarm>> = prefs.map { it.alarms() }.distinctUntilChanged()

    val guard: Flow<GuardSettings> = prefs.map { it.decode(GUARD, GuardSettings.serializer()) ?: GuardSettings() }.distinctUntilChanged()

    override val active: Flow<ActiveAlarm?> = prefs.map { it.decode(ACTIVE, ActiveAlarm.serializer()) }.distinctUntilChanged()

    suspend fun alarm(id: Int): QuizAlarm? = alarms.first().firstOrNull { it.id == id }

    suspend fun currentAlarms(): List<QuizAlarm> = alarms.first()

    suspend fun currentGuard(): GuardSettings = guard.first()

    override suspend fun currentActive(): ActiveAlarm? = active.first()

    /** Rules for a new alarm: those of the alarm saved last, else the guard's. */
    suspend fun defaultRules(): ChallengeRules =
        currentAlarms().maxByOrNull { it.id }?.rules ?: currentGuard().rules

    /** Adds [alarm] (an [QuizAlarm.id] of 0 gets a new ID) or replaces the alarm with its ID; returns it as saved. */
    suspend fun save(alarm: QuizAlarm): QuizAlarm {
        lateinit var saved: QuizAlarm
        dataStore.edit { prefs ->
            val list = prefs.alarms().toMutableList()
            saved = if (alarm.id == 0) {
                val id = (prefs[NEXT_ID] ?: 1).coerceAtLeast((list.maxOfOrNull { it.id } ?: 0) + 1)
                prefs[NEXT_ID] = id + 1
                alarm.copy(id = id)
            } else {
                alarm
            }
            saved = saved.copy(rules = saved.rules.normalized(), days = saved.days.filter { it in 1..7 }.toSet())
            val index = list.indexOfFirst { it.id == saved.id }
            if (index >= 0) list[index] = saved else list += saved
            prefs.encode(ALARMS, list, LIST)
        }
        return saved
    }

    suspend fun setEnabled(id: Int, enabled: Boolean) = update(id) { it.copy(enabled = enabled) }

    suspend fun delete(id: Int) {
        dataStore.edit { prefs -> prefs.encode(ALARMS, prefs.alarms().filterNot { it.id == id }, LIST) }
    }

    private suspend fun update(id: Int, change: (QuizAlarm) -> QuizAlarm) {
        dataStore.edit { prefs -> prefs.encode(ALARMS, prefs.alarms().map { if (it.id == id) change(it) else it }, LIST) }
    }

    suspend fun saveGuard(guard: GuardSettings) {
        dataStore.edit { it.encode(GUARD, guard.copy(rules = guard.rules.normalized()), GuardSettings.serializer()) }
    }

    /**
     * Starts ringing [candidate], unless an alarm is ringing already: then that one carries on with its answers so
     * far (a second alarm going off does not reset the questions). Returns the alarm that is ringing.
     */
    suspend fun startRinging(candidate: ActiveAlarm): ActiveAlarm {
        lateinit var ringing: ActiveAlarm
        dataStore.edit { prefs ->
            val current = prefs.decode(ACTIVE, ActiveAlarm.serializer())
            ringing = current?.takeUnless { it.isComplete } ?: candidate
            prefs.encode(ACTIVE, ringing, ActiveAlarm.serializer())
        }
        return ringing
    }

    /** Records one answer to the ringing alarm's questions; returns the updated alarm (`null` if none is ringing). */
    override suspend fun recordAnswer(right: Boolean): ActiveAlarm? = updateActive { it.copy(progress = it.progress.record(right), asked = it.asked + 1) }

    /** Moves past a question without answering it (one that can no longer be shown). */
    override suspend fun skipQuestion(): ActiveAlarm? = updateActive { it.copy(asked = it.asked + 1) }

    private suspend fun updateActive(change: (ActiveAlarm) -> ActiveAlarm): ActiveAlarm? {
        var updated: ActiveAlarm? = null
        dataStore.edit { prefs ->
            val current = prefs.decode(ACTIVE, ActiveAlarm.serializer()) ?: return@edit
            updated = change(current).also { prefs.encode(ACTIVE, it, ActiveAlarm.serializer()) }
        }
        return updated
    }

    /** The alarm has been turned off. */
    override suspend fun clearActive() {
        dataStore.edit { it.remove(ACTIVE) }
    }

    private fun Preferences.alarms(): List<QuizAlarm> =
        (decode(ALARMS, LIST) ?: emptyList()).sortedWith(compareBy({ it.hour }, { it.minute }, { it.id }))

    private fun <T> Preferences.decode(key: Preferences.Key<String>, serializer: KSerializer<T>): T? {
        val text = this[key] ?: return null
        return try {
            JSON.decodeFromString(serializer, text)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun <T> MutablePreferences.encode(key: Preferences.Key<String>, value: T, serializer: KSerializer<T>) {
        this[key] = JSON.encodeToString(serializer, value)
    }

    private companion object {
        val ALARMS = stringPreferencesKey("alarms")
        val GUARD = stringPreferencesKey("guard")
        val ACTIVE = stringPreferencesKey("active")
        val NEXT_ID = intPreferencesKey("next_id")
        val LIST = ListSerializer(QuizAlarm.serializer())
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
