package io.github.fianna76.studypack.di

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import io.github.fianna76.studypack.BuildConfig
import io.github.fianna76.studypack.alarm.AlarmScheduler
import io.github.fianna76.studypack.alarm.AlarmStore
import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.data.db.StudyPackDatabase
import io.github.fianna76.studypack.data.files.NoteFileStore
import io.github.fianna76.studypack.data.pdf.PdfDocuments
import io.github.fianna76.studypack.data.settings.ReadingPreferences
import io.github.fianna76.studypack.importing.ImportCoordinator
import io.github.fianna76.studypack.sync.ProgressExporter
import io.github.fianna76.studypack.sync.SyncEngine
import io.github.fianna76.studypack.sync.SyncScheduler
import io.github.fianna76.studypack.sync.SyncSettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency injection: the one place that creates and owns app-wide singletons. At this
 * size a hand-written container keeps the build simple (Hilt would be overkill).
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    /** Scope for work that must outlive any single screen (imports, saving results). */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val database by lazy { StudyPackDatabase.create(appContext) }

    val files by lazy { NoteFileStore(appContext.filesDir, appContext.cacheDir) }

    val pdfDocuments by lazy { PdfDocuments(appContext) }

    // A finished quiz changes progress, so it asks for a sync (which does nothing while sync is off).
    val repository by lazy { StudyRepository(database, files, onSessionSaved = { syncScheduler.requestSync() }) }

    /** The container is the single owner of the DataStore, as DataStore requires one instance per file. */
    val readingPreferences by lazy {
        ReadingPreferences(PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("settings") })
    }

    /** The topic filters each quiz setup screen last had (its own DataStore file). */
    val quizFilters by lazy {
        io.github.fianna76.studypack.data.settings.QuizFilterPreferences(
            PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("quiz_filters") },
        )
    }

    /** How questions are asked (recall first, confidence, relearning, mixed topics), for every quiz. */
    val quizOptions by lazy {
        io.github.fianna76.studypack.data.settings.QuizOptionsStore(
            PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("quiz_options") },
        )
    }

    /** The focus timer's settings and the block running now (their own DataStore file). */
    val focusStore by lazy {
        io.github.fianna76.studypack.focus.FocusStore(PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("focus") })
    }

    /** Finished focus blocks, for the dashboard. */
    val focusDao by lazy { database.focusDao() }

    val focusController by lazy { io.github.fianna76.studypack.focus.FocusController(appContext, focusStore, focusDao) }

    val importCoordinator by lazy {
        ImportCoordinator(appContext.contentResolver, appContext.assets, repository, files, pdfDocuments, applicationScope)
    }

    /** Drive sync settings, in their own DataStore file (not backed up to the cloud: it holds the token). */
    val syncSettings by lazy {
        SyncSettings(
            PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("sync") },
            defaultDeviceName = SyncSettings.slug(Build.MODEL ?: "").ifEmpty { "phone" },
        )
    }

    val syncEngine by lazy {
        SyncEngine(
            settings = syncSettings,
            dao = database.syncDao(),
            repository = repository,
            importer = importCoordinator,
            exporter = ProgressExporter(database.syncDao(), BuildConfig.VERSION_NAME),
            downloadDir = File(appContext.cacheDir, "sync"),
        )
    }

    val syncScheduler by lazy { SyncScheduler(appContext, syncSettings, applicationScope) }

    /** Group games: the online relay's address (its own DataStore file). */
    val gameSettings by lazy {
        io.github.fianna76.studypack.game.GameSettings(
            PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("game") },
            builtIn = BuildConfig.RELAY_URL,
        )
    }

    /** Quiz alarms and the guard for the phone's other alarms (their own DataStore file). */
    val alarmStore by lazy {
        AlarmStore(PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("alarms") })
    }

    val alarmScheduler by lazy { AlarmScheduler(appContext, alarmStore) }

    /** The Instagram Reels lock: its settings, today's Reels time and its questions (their own DataStore file). */
    val reelsStore by lazy {
        io.github.fianna76.studypack.reels.ReelsStore(PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("reels") })
    }

    /**
     * The next quiz for the group game being hosted, set up on a setup screen opened from the game ("Play another
     * quiz"). The game's screen collects it and opens it in the same lobby.
     */
    val nextGame = kotlinx.coroutines.flow.MutableSharedFlow<io.github.fianna76.studypack.ui.navigation.GameRoute>(extraBufferCapacity = 1)

    /** Files from the sync folder that did not import, for the settings screen. */
    fun observeSyncProblems() = database.syncDao().observeProblems()
}
