package io.github.fianna76.studypack.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Packs, questions, diagrams, memorisation items, notes, answer history and Drive sync state. Schemas are exported to `app/schemas/` so future
 * versions can ship tested migrations instead of destructive upgrades.
 */
@Database(
    entities = [
        ModuleEntity::class,
        PackEntity::class,
        TopicEntity::class,
        QuestionEntity::class,
        NoteFileEntity::class,
        QuestionStatEntity::class,
        SessionResultEntity::class,
        SyncFileEntity::class,
        DiagramEntity::class,
        MemoriseEntity::class,
        AnswerLogEntity::class,
        FocusBlockEntity::class,
    ],
    version = 7,
    exportSchema = true,
    autoMigrations = [
        // 1 → 2: note_files.rsvpWord (speed reading resumes at the exact word).
        AutoMigration(from = 1, to = 2),
        // 2 → 3: question_stats.skipped and session_results.skipped ("Don't know").
        AutoMigration(from = 2, to = 3),
        // 3 → 4: sync_files (Drive sync).
        AutoMigration(from = 3, to = 4),
        // 4 → 5: diagrams and questions.diagramJson (diagrams in quizzes).
        AutoMigration(from = 4, to = 5),
        // 5 → 6: memorise_items and questions.memoriseId (the memorisation helper).
        AutoMigration(from = 5, to = 6),
        // 6 → 7: spaced review (question_stats.stability/difficulty), questions.distractorWhy/level, answer_log and
        // focus_blocks (calibration and the focus dashboard).
        AutoMigration(from = 6, to = 7),
    ],
)
@TypeConverters(Converters::class)
abstract class StudyPackDatabase : RoomDatabase() {

    abstract fun libraryDao(): LibraryDao

    abstract fun statsDao(): StatsDao

    abstract fun syncDao(): SyncDao

    abstract fun focusDao(): FocusDao

    companion object {
        private const val NAME = "studypack.db"

        fun create(context: Context): StudyPackDatabase =
            Room.databaseBuilder(context, StudyPackDatabase::class.java, NAME).build()

        fun inMemory(context: Context): StudyPackDatabase =
            Room.inMemoryDatabaseBuilder(context, StudyPackDatabase::class.java).allowMainThreadQueries().build()
    }
}

/** Lists of strings are stored as JSON arrays. */
class Converters {
    private val serializer = ListSerializer(String.serializer())

    @TypeConverter
    fun fromList(value: List<String>): String = Json.encodeToString(serializer, value)

    @TypeConverter
    fun toList(value: String): List<String> = if (value.isEmpty()) emptyList() else Json.decodeFromString(serializer, value)
}
