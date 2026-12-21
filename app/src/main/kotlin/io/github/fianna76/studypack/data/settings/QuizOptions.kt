package io.github.fianna76.studypack.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * How questions are asked, for every quiz (set on the quiz setup screen):
 * - [recallFirst]: the answers stay hidden until "Show answers", so the answer is recalled before it is recognised;
 * - [askConfidence]: tutor mode asks "Sure, unsure or guessing?" before showing whether the answer was right;
 * - [relearn]: a question answered wrong (or "Don't know") comes back later in the same quiz, until it is answered
 *   right once (successive relearning);
 * - [mixTopics]: the questions are ordered so the same topic doesn't come twice in a row (interleaving).
 */
data class QuizOptions(
    val recallFirst: Boolean = false,
    val askConfidence: Boolean = true,
    val relearn: Boolean = true,
    val mixTopics: Boolean = true,
)

class QuizOptionsStore(private val dataStore: DataStore<Preferences>) {

    val options: Flow<QuizOptions> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { prefs ->
            val defaults = QuizOptions()
            QuizOptions(
                recallFirst = prefs[RECALL_FIRST] ?: defaults.recallFirst,
                askConfidence = prefs[CONFIDENCE] ?: defaults.askConfidence,
                relearn = prefs[RELEARN] ?: defaults.relearn,
                mixTopics = prefs[MIX] ?: defaults.mixTopics,
            )
        }

    suspend fun current(): QuizOptions = options.first()

    suspend fun save(options: QuizOptions) {
        dataStore.edit {
            it[RECALL_FIRST] = options.recallFirst
            it[CONFIDENCE] = options.askConfidence
            it[RELEARN] = options.relearn
            it[MIX] = options.mixTopics
        }
    }

    private companion object {
        val RECALL_FIRST = booleanPreferencesKey("recallFirst")
        val CONFIDENCE = booleanPreferencesKey("askConfidence")
        val RELEARN = booleanPreferencesKey("relearn")
        val MIX = booleanPreferencesKey("mixTopics")
    }
}
