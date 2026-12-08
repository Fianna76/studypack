package io.github.fianna76.studypack.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException

/**
 * The topic filters chosen on a quiz setup screen: the topics switched off (so topics added to the pack later start
 * switched on), "Demo-asked only" and the kinds of question left out.
 */
data class SavedFilters(
    val excludedTopics: Set<String> = emptySet(),
    val demoAskedOnly: Boolean = false,
    /** The number of questions on the length slider, `null` for the default. */
    val questionCount: Int? = null,
    /** [io.github.fianna76.studypack.quiz.QuizCategory] names switched off. */
    val excludedCategories: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = excludedTopics.isEmpty() && !demoAskedOnly && questionCount == null && excludedCategories.isEmpty()
}

/** Where quiz setup keeps its filters, so they survive leaving the screen, a cancelled quiz and the app closing. */
interface QuizFilterStore {
    suspend fun load(scope: String): SavedFilters?

    /** Saves the filters for [scope]; empty filters forget it. */
    suspend fun save(scope: String, filters: SavedFilters)

    companion object {
        /** One pack's setup, or a whole module's. */
        fun scope(moduleCode: String, packId: String?): String = if (packId != null) "pack:$packId" else "module:$moduleCode"
    }
}

/** [QuizFilterStore] in its own DataStore file. */
class QuizFilterPreferences(private val dataStore: DataStore<Preferences>) : QuizFilterStore {

    override suspend fun load(scope: String): SavedFilters? {
        val prefs = dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first()
        val excluded = prefs[excludedKey(scope)]
        val demo = prefs[demoKey(scope)]
        val count = prefs[countKey(scope)]
        val categories = prefs[categoriesKey(scope)]
        if (excluded == null && demo == null && count == null && categories == null) return null
        return SavedFilters(excluded.orEmpty(), demo ?: false, count, categories.orEmpty())
    }

    override suspend fun save(scope: String, filters: SavedFilters) {
        dataStore.edit {
            if (filters.isEmpty) {
                it.remove(excludedKey(scope))
                it.remove(demoKey(scope))
                it.remove(countKey(scope))
                it.remove(categoriesKey(scope))
            } else {
                it[excludedKey(scope)] = filters.excludedTopics
                it[demoKey(scope)] = filters.demoAskedOnly
                if (filters.questionCount != null) it[countKey(scope)] = filters.questionCount else it.remove(countKey(scope))
                it[categoriesKey(scope)] = filters.excludedCategories
            }
        }
    }

    private fun excludedKey(scope: String) = stringSetPreferencesKey("off:$scope")

    private fun demoKey(scope: String) = booleanPreferencesKey("demo:$scope")

    private fun countKey(scope: String) = intPreferencesKey("count:$scope")

    private fun categoriesKey(scope: String) = stringSetPreferencesKey("categoriesOff:$scope")
}
