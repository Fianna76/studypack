package io.github.fianna76.studypack.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A module (for example EE5105). Packs and notes are grouped under it in the library. */
@Entity(tableName = "modules")
data class ModuleEntity(
    @PrimaryKey val code: String,
    val name: String?,
)

@Entity(
    tableName = "packs",
    foreignKeys = [ForeignKey(entity = ModuleEntity::class, parentColumns = ["code"], childColumns = ["moduleCode"])],
    indices = [Index("moduleCode")],
)
data class PackEntity(
    @PrimaryKey val id: String,
    val moduleCode: String,
    val title: String,
    val version: String,
    val created: String,
    val description: String?,
    /** File names of the companion notes PDFs (`pack.notes`), to attach them on import. */
    val notes: List<String>,
    val importedAt: Long,
)

@Entity(
    tableName = "topics",
    primaryKeys = ["packId", "id"],
    foreignKeys = [ForeignKey(entity = PackEntity::class, parentColumns = ["id"], childColumns = ["packId"], onDelete = ForeignKey.CASCADE)],
)
data class TopicEntity(
    val packId: String,
    val id: String,
    val name: String,
    val description: String?,
    /** Position in the pack file, so chips keep the author's order. */
    val ordinal: Int,
)

@Entity(
    tableName = "questions",
    primaryKeys = ["packId", "id"],
    foreignKeys = [ForeignKey(entity = PackEntity::class, parentColumns = ["id"], childColumns = ["packId"], onDelete = ForeignKey.CASCADE)],
)
data class QuestionEntity(
    val packId: String,
    val id: String,
    /** Position in the pack file: sessions are built from a stable pool order, so seeds reproduce. */
    val ordinal: Int,
    val topicId: String,
    val type: String,
    val difficulty: Int,
    val prompt: String,
    val correct: String,
    val distractors: List<String>,
    val explanation: String,
    val modelAnswer: String?,
    val sayIt: String?,
    val variantGroup: String?,
    val source: String?,
    val tags: List<String>,
    /** The question's diagrams ([io.github.fianna76.studypack.quiz.QuestionDiagrams] as JSON), or `null`. */
    val diagramJson: String? = null,
    /** The memorisation item the question tests, if any. */
    val memoriseId: String? = null,
)

/** A memorisation item from a pack's `memorise` list, stored as JSON. */
@Entity(
    tableName = "memorise_items",
    primaryKeys = ["packId", "id"],
    foreignKeys = [ForeignKey(entity = PackEntity::class, parentColumns = ["id"], childColumns = ["packId"], onDelete = ForeignKey.CASCADE)],
)
data class MemoriseEntity(
    val packId: String,
    val id: String,
    val ordinal: Int,
    /** The [io.github.fianna76.studypack.quiz.MemoriseItem] as JSON. */
    val json: String,
)

/** A diagram from a pack's `diagrams` list, stored as its JSON spec. */
@Entity(
    tableName = "diagrams",
    primaryKeys = ["packId", "id"],
    foreignKeys = [ForeignKey(entity = PackEntity::class, parentColumns = ["id"], childColumns = ["packId"], onDelete = ForeignKey.CASCADE)],
)
data class DiagramEntity(
    val packId: String,
    val id: String,
    val ordinal: Int,
    /** The [io.github.fianna76.studypack.quiz.Diagram] as JSON. */
    val json: String,
)

@Entity(
    tableName = "note_files",
    foreignKeys = [ForeignKey(entity = ModuleEntity::class, parentColumns = ["code"], childColumns = ["moduleCode"])],
    indices = [Index("moduleCode")],
)
data class NoteFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val moduleCode: String,
    /** The original file name, used to match `pack.notes`. */
    val fileName: String,
    val displayTitle: String,
    /** Path relative to the app's files directory. */
    val internalPath: String,
    val pageCount: Int,
    /** Zero-based page the viewer was last on. */
    val lastPage: Int,
    val importedAt: Long,
    /** Speed reading: the word reached, counted through the whole document; -1 if never read. */
    @ColumnInfo(defaultValue = "-1") val rsvpWord: Int = -1,
)

/**
 * Answer history for one question. Deliberately not linked to [QuestionEntity] by a foreign key,
 * so history survives re-importing a pack; it is removed when the pack is deleted.
 */
@Entity(tableName = "question_stats", primaryKeys = ["packId", "questionId"])
data class QuestionStatEntity(
    val packId: String,
    val questionId: String,
    val seen: Int,
    val wrong: Int,
    val lastSeenAt: Long?,
    val lastCorrect: Boolean?,
    /** Times skipped with "Don't know" since last answered right; above 0 = marked for revision. */
    @ColumnInfo(defaultValue = "0") val skipped: Int = 0,
)

/** A finished (or ended early) quiz, for "last score" and "best score". */
@Entity(tableName = "session_results", indices = [Index("moduleCode")])
data class SessionResultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val moduleCode: String,
    val startedAt: Long,
    val endedAt: Long,
    /** The [io.github.fianna76.studypack.quiz.QuizLength] name, or `RETRY`. */
    val mode: String,
    val examMode: Boolean,
    val packIds: List<String>,
    val total: Int,
    val answered: Int,
    val correct: Int,
    /** Per-topic scores as JSON (`[{"topicId":…,"correct":…,"answered":…}]`). */
    val perTopicJson: String,
    val seed: Long,
    /** Questions skipped with "Don't know" (included in [answered], not correct). */
    @ColumnInfo(defaultValue = "0") val skipped: Int = 0,
)

/**
 * Drive sync: one row per file seen in the sync folder's `packs/`. A file is downloaded again
 * only when its `modified` time or size changes, so a pack deleted in the app stays deleted.
 */
@Entity(tableName = "sync_files")
data class SyncFileEntity(
    @PrimaryKey val driveFileId: String,
    val name: String,
    /** Drive's last-modified time (epoch ms) when the file was last downloaded. */
    val modified: Long,
    val size: Long,
    /** When it was last imported (or found already up to date); `null` if it never was. */
    val importedAt: Long?,
    /** The pack ID, or the notes PDF's path in app storage, once imported. */
    val localPath: String?,
    /** Why the last attempt did not import it, in plain English; `null` if it did. */
    val lastError: String?,
    /** A notes PDF whose module is not known yet: retried when a pack names it. */
    @ColumnInfo(defaultValue = "0") val waiting: Boolean = false,
)
