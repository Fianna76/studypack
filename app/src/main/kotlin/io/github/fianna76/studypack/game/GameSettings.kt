package io.github.fianna76.studypack.game

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * The online relay for group games across networks: the address saved in a game lobby, else the one built in
 * (game/relay.json, [builtIn]), else none (games are then on the local network only).
 */
class GameSettings(private val dataStore: DataStore<Preferences>, private val builtIn: String) {

    val relay: Flow<String?> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { RelayConnection.normalize(it[RELAY] ?: builtIn) }

    suspend fun currentRelay(): String? = relay.first()

    /** Saves the relay address ("" for none). */
    suspend fun setRelay(url: String) {
        dataStore.edit { it[RELAY] = RelayConnection.normalize(url) ?: "" }
    }

    private companion object {
        val RELAY = stringPreferencesKey("relay_url")
    }
}
