package io.github.fianna76.studypack.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.Locale

/** Drive sync settings and the last sync's outcome. */
data class SyncConfig(
    val relayUrl: String = "",
    val token: String = "",
    val deviceName: String = "",
    val wifiOnly: Boolean = true,
    val enabled: Boolean = false,
    val lastSyncAt: Long? = null,
    /** A short summary ("2 packs updated") or the error, in plain English. */
    val lastResult: String? = null,
    /** Whether [lastResult] is an error. */
    val lastFailed: Boolean = false,
    /** Hash of the progress last uploaded, so unchanged progress is not uploaded again. */
    val lastProgressHash: String? = null,
) {
    val isConfigured get() = relayUrl.isNotBlank() && token.isNotBlank() && deviceName.isNotBlank()

    /** Sync runs only when switched on and filled in. */
    val isActive get() = enabled && isConfigured
}

/**
 * Stored in their own DataStore file, which is left out of cloud backups (see backup_rules.xml),
 * so the token stays on the phone.
 */
class SyncSettings(private val dataStore: DataStore<Preferences>, private val defaultDeviceName: String) {

    val config: Flow<SyncConfig> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { p ->
            SyncConfig(
                relayUrl = p[URL].orEmpty(),
                token = p[TOKEN].orEmpty(),
                deviceName = p[DEVICE] ?: defaultDeviceName,
                wifiOnly = p[WIFI_ONLY] ?: true,
                enabled = p[ENABLED] ?: false,
                lastSyncAt = p[LAST_SYNC_AT],
                lastResult = p[LAST_RESULT],
                lastFailed = p[LAST_FAILED] ?: false,
                lastProgressHash = p[PROGRESS_HASH],
            )
        }

    suspend fun current(): SyncConfig = config.first()

    /** Saves the connection settings. A new URL or device folder uploads progress again. */
    suspend fun save(relayUrl: String, token: String, deviceName: String, wifiOnly: Boolean, enabled: Boolean) {
        dataStore.edit { p ->
            val url = relayUrl.trim()
            val device = slug(deviceName).ifEmpty { defaultDeviceName }
            if (p[URL] != url || p[DEVICE] != device) p.remove(PROGRESS_HASH)
            p[URL] = url
            p[TOKEN] = token.trim()
            p[DEVICE] = device
            p[WIFI_ONLY] = wifiOnly
            p[ENABLED] = enabled
        }
    }

    suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit { it[ENABLED] = enabled }
    }

    suspend fun recordResult(at: Long, summary: String, failed: Boolean) {
        dataStore.edit {
            it[LAST_SYNC_AT] = at
            it[LAST_RESULT] = summary
            it[LAST_FAILED] = failed
        }
    }

    suspend fun setProgressHash(hash: String) {
        dataStore.edit { it[PROGRESS_HASH] = hash }
    }

    companion object {
        private val URL = stringPreferencesKey("relay_url")
        private val TOKEN = stringPreferencesKey("token")
        private val DEVICE = stringPreferencesKey("device_name")
        private val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        private val ENABLED = booleanPreferencesKey("enabled")
        private val LAST_SYNC_AT = longPreferencesKey("last_sync_at")
        private val LAST_RESULT = stringPreferencesKey("last_result")
        private val LAST_FAILED = booleanPreferencesKey("last_failed")
        private val PROGRESS_HASH = stringPreferencesKey("last_progress_hash")

        /** A folder-safe device name: lower case letters, digits and dashes ("Pixel 8" → "pixel-8"). */
        fun slug(name: String): String =
            name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
    }
}
