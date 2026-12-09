package io.github.fianna76.studypack.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.fianna76.studypack.quiz.MemoriseSettings
import io.github.fianna76.speedread.rsvp.WordsPerMinute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/** The speed-reading tool's settings (and the memorisation helper's, in the same file). */
data class ReadingSettings(
    val wordsPerMinute: Int = WordsPerMinute.DEFAULT,
)

class ReadingPreferences(private val dataStore: DataStore<Preferences>) {

    val settings: Flow<ReadingSettings> = dataStore.data
        .catch { if (it is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw it }
        .map { prefs -> ReadingSettings(wordsPerMinute = WordsPerMinute.clamp(prefs[WPM] ?: WordsPerMinute.DEFAULT)) }

    /** The memorisation helper's timings, repeats and order. */
    val memorise: Flow<MemoriseSettings> = dataStore.data
        .catch { if (it is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw it }
        .map { prefs ->
            val d = MemoriseSettings()
            MemoriseSettings(
                cueMs = (prefs[MEM_CUE] ?: d.cueMs).coerceIn(MemoriseSettings.CUE_RANGE),
                revealMs = (prefs[MEM_REVEAL] ?: d.revealMs).coerceIn(MemoriseSettings.REVEAL_RANGE),
                pauseMs = (prefs[MEM_PAUSE] ?: d.pauseMs).coerceIn(MemoriseSettings.PAUSE_RANGE),
                repeats = (prefs[MEM_REPEATS] ?: d.repeats).coerceIn(MemoriseSettings.REPEAT_RANGE),
                cycle = prefs[MEM_CYCLE] ?: d.cycle,
            )
        }

    suspend fun setMemorise(settings: MemoriseSettings) {
        dataStore.edit {
            it[MEM_CUE] = settings.cueMs.coerceIn(MemoriseSettings.CUE_RANGE)
            it[MEM_REVEAL] = settings.revealMs.coerceIn(MemoriseSettings.REVEAL_RANGE)
            it[MEM_PAUSE] = settings.pauseMs.coerceIn(MemoriseSettings.PAUSE_RANGE)
            it[MEM_REPEATS] = settings.repeats.coerceIn(MemoriseSettings.REPEAT_RANGE)
            it[MEM_CYCLE] = settings.cycle
        }
    }

    /** Where a memorisation run in [scope] was left (an encoded position), or `null`. */
    suspend fun memoriseResume(scope: String): String? =
        dataStore.data.catch { if (it is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw it }
            .first()[stringPreferencesKey("memorise_resume:$scope")]

    suspend fun setMemoriseResume(scope: String, value: String?) {
        val key = stringPreferencesKey("memorise_resume:$scope")
        dataStore.edit { if (value == null) it.remove(key) else it[key] = value }
    }

    suspend fun setWordsPerMinute(wpm: Int) {
        dataStore.edit { it[WPM] = WordsPerMinute.clamp(wpm) }
    }

    private companion object {
        val WPM = intPreferencesKey("rsvp_wpm")
        val MEM_CUE = longPreferencesKey("memorise_cue_ms")
        val MEM_REVEAL = longPreferencesKey("memorise_reveal_ms")
        val MEM_PAUSE = longPreferencesKey("memorise_pause_ms")
        val MEM_REPEATS = intPreferencesKey("memorise_repeats")
        val MEM_CYCLE = booleanPreferencesKey("memorise_cycle")
    }
}
