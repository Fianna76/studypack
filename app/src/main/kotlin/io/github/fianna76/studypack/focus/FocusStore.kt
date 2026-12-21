package io.github.fianna76.studypack.focus

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException

/** The note left at the end of the last block ("Park it"): where to pick up next time. */
@Serializable
data class ParkedNote(val task: String, val plan: String, val note: String, val at: Long)

/** The focus timer's settings, the session going now and the last parked note, in their own DataStore file. */
class FocusStore(private val dataStore: DataStore<Preferences>) {

    private val prefs: Flow<Preferences> = dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    val settings: Flow<FocusSettings> = prefs.map { it.decode(SETTINGS, FocusSettings.serializer()) ?: FocusSettings() }.distinctUntilChanged()

    val run: Flow<FocusRun?> = prefs.map { it.decode(RUN, FocusRun.serializer()) }.distinctUntilChanged()

    val parked: Flow<ParkedNote?> = prefs.map { it.decode(PARKED, ParkedNote.serializer()) }.distinctUntilChanged()

    suspend fun currentSettings(): FocusSettings = settings.first()

    suspend fun currentRun(): FocusRun? = run.first()

    suspend fun saveSettings(settings: FocusSettings) {
        dataStore.edit { it.encode(SETTINGS, settings.normalized(), FocusSettings.serializer()) }
    }

    /** Replaces the session going now (`null` ends it); returns what was stored. */
    suspend fun saveRun(run: FocusRun?): FocusRun? {
        dataStore.edit { if (run == null) it.remove(RUN) else it.encode(RUN, run, FocusRun.serializer()) }
        return run
    }

    /** Changes the session going now, if there is one; returns the result. */
    suspend fun updateRun(change: (FocusRun) -> FocusRun): FocusRun? {
        var updated: FocusRun? = null
        dataStore.edit { prefs ->
            val current = prefs.decode(RUN, FocusRun.serializer()) ?: return@edit
            updated = change(current).also { prefs.encode(RUN, it, FocusRun.serializer()) }
        }
        return updated
    }

    suspend fun park(note: ParkedNote) {
        dataStore.edit { it.encode(PARKED, note, ParkedNote.serializer()) }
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
        val RUN = stringPreferencesKey("run")
        val PARKED = stringPreferencesKey("parked")
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
