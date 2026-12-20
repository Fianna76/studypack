package io.github.fianna76.studypack.reels

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.fianna76.studypack.alarm.ActiveAlarm
import io.github.fianna76.studypack.alarm.AlarmSource
import io.github.fianna76.studypack.alarm.ChallengeSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.random.Random

/**
 * The Reels lock's settings, today's Reels time, and the questions asked while Reels are locked, in their own
 * DataStore file. The questions are kept as an [ActiveAlarm] so the alarm's question screen can ask them; this store
 * is separate from the alarms', so nothing here ever rings.
 */
class ReelsStore(private val dataStore: DataStore<Preferences>) : ChallengeSource {

    private val prefs: Flow<Preferences> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    val settings: Flow<ReelsSettings> =
        prefs.map { it.decode(SETTINGS, ReelsSettings.serializer()) ?: ReelsSettings() }.distinctUntilChanged()

    val usage: Flow<ReelsUsage> = prefs.map { it.decode(USAGE, ReelsUsage.serializer()) ?: ReelsUsage() }.distinctUntilChanged()

    override val active: Flow<ActiveAlarm?> = prefs.map { it.decode(ACTIVE, ActiveAlarm.serializer()) }.distinctUntilChanged()

    suspend fun currentSettings(): ReelsSettings = settings.first()

    suspend fun currentUsage(): ReelsUsage = usage.first()

    override suspend fun currentActive(): ActiveAlarm? = active.first()

    suspend fun saveSettings(settings: ReelsSettings) {
        dataStore.edit { it.encode(SETTINGS, settings.normalized(), ReelsSettings.serializer()) }
    }

    /** Adds [ms] of Reels watched on [today] (a new day starts again with the grace period); returns the new total. */
    suspend fun addWatched(today: Long, ms: Long): ReelsUsage {
        lateinit var updated: ReelsUsage
        dataStore.edit { prefs ->
            val usage = ReelsBudget.forDay(prefs.decode(USAGE, ReelsUsage.serializer()) ?: ReelsUsage(), today)
            updated = usage.copy(watchedMs = usage.watchedMs + ms.coerceAtLeast(0))
            prefs.encode(USAGE, updated, ReelsUsage.serializer())
        }
        return updated
    }

    /**
     * Reels have locked: starts a run of questions with the current rules, unless one is going already (then it
     * carries on with its answers so far). Returns the run.
     */
    suspend fun lock(label: String): ActiveAlarm {
        val rules = currentSettings().rules
        lateinit var run: ActiveAlarm
        dataStore.edit { prefs ->
            val current = prefs.decode(ACTIVE, ActiveAlarm.serializer())
            run = current?.takeUnless { it.isComplete }
                ?: ActiveAlarm(AlarmSource.Test(null), label, rules, System.currentTimeMillis(), Random.nextLong())
            prefs.encode(ACTIVE, run, ActiveAlarm.serializer())
        }
        return run
    }

    override suspend fun recordAnswer(right: Boolean): ActiveAlarm? =
        updateActive { it.copy(progress = it.progress.record(right), asked = it.asked + 1) }

    override suspend fun skipQuestion(): ActiveAlarm? = updateActive { it.copy(asked = it.asked + 1) }

    /** The questions are done: Reels unlock for another interval of watching. */
    override suspend fun clearActive() {
        dataStore.edit { prefs ->
            if (prefs[ACTIVE] == null) return@edit
            prefs.remove(ACTIVE)
            val settings = prefs.decode(SETTINGS, ReelsSettings.serializer()) ?: ReelsSettings()
            val usage = prefs.decode(USAGE, ReelsUsage.serializer()) ?: ReelsUsage()
            prefs.encode(USAGE, ReelsBudget.unlock(usage, settings), ReelsUsage.serializer())
        }
    }

    private suspend fun updateActive(change: (ActiveAlarm) -> ActiveAlarm): ActiveAlarm? {
        var updated: ActiveAlarm? = null
        dataStore.edit { prefs ->
            val current = prefs.decode(ACTIVE, ActiveAlarm.serializer()) ?: return@edit
            updated = change(current).also { prefs.encode(ACTIVE, it, ActiveAlarm.serializer()) }
        }
        return updated
    }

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
        val SETTINGS = stringPreferencesKey("settings")
        val USAGE = stringPreferencesKey("usage")
        val ACTIVE = stringPreferencesKey("active")
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
