package io.github.fianna76.studypack.sync

import io.github.fianna76.studypack.data.db.QuestionStatEntity
import io.github.fianna76.studypack.data.db.SyncDao
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.security.MessageDigest
import java.time.Instant

/** A progress document ready to upload, and the hash of everything in it except the export time. */
class ProgressExport(val bytes: ByteArray, val hash: String)

/**
 * Writes the answer history, quiz scores and reading positions as one JSON document
 * (`studypack-progress`, schema 1). Everything is keyed by pack ID, question ID, module code and
 * file name, never by database row IDs, so the file still means the same after a reinstall.
 * Times are epoch milliseconds. A quiz in progress is not included: it lives only in the open
 * screen's saved state until it is finished.
 */
class ProgressExporter(private val dao: SyncDao, private val appVersion: String) {

    suspend fun export(device: String, now: Long): ProgressExport {
        val packs = dao.allPacks()
        val stats = dao.allStats().groupBy { it.packId }
        val sessions = dao.allSessions()
        val notes = dao.allNotes()
        val packEntries = packs.map { pack ->
            buildJsonObject {
                put("packId", pack.id)
                put("packVersion", pack.version)
                put("title", pack.title)
                put("moduleCode", pack.moduleCode)
                put("importedAt", pack.importedAt)
                putJsonArray("questions") { stats[pack.id].orEmpty().forEach { add(it.toJson()) } }
            }
        } + stats.keys.filter { id -> packs.none { it.id == id } }.map { id ->
            // History whose pack is no longer imported (kept by older versions); no version known.
            buildJsonObject {
                put("packId", id)
                put("packVersion", null as String?)
                putJsonArray("questions") { stats[id].orEmpty().forEach { add(it.toJson()) } }
            }
        }
        val content = buildJsonObject {
            put("format", FORMAT)
            put("schemaVersion", SCHEMA_VERSION)
            put("device", device)
            put("appVersion", appVersion)
            put("packs", JsonArray(packEntries))
            putJsonArray("sessions") {
                sessions.forEach { s ->
                    add(
                        buildJsonObject {
                            put("moduleCode", s.moduleCode)
                            putJsonArray("packIds") { s.packIds.forEach { add(JsonPrimitive(it)) } }
                            put("mode", s.mode)
                            put("examMode", s.examMode)
                            put("startedAt", s.startedAt)
                            put("endedAt", s.endedAt)
                            put("total", s.total)
                            put("answered", s.answered)
                            put("correct", s.correct)
                            put("dontKnow", s.skipped)
                            put("seed", s.seed)
                            put("perTopic", runCatching { Json.parseToJsonElement(s.perTopicJson) }.getOrElse { buildJsonArray { } })
                        },
                    )
                }
            }
            putJsonArray("notes") {
                notes.forEach { n ->
                    add(
                        buildJsonObject {
                            put("moduleCode", n.moduleCode)
                            put("fileName", n.fileName)
                            put("pageCount", n.pageCount)
                            put("lastPage", n.lastPage)
                            put("speedReadWord", n.rsvpWord)
                        },
                    )
                }
            }
        }
        val hash = sha256(content.toString().toByteArray())
        // exportedAt goes first for readability; it is left out of the hash so an unchanged history is not re-uploaded.
        val document = JsonObject(
            linkedMapOf<String, JsonElement>().apply {
                put("format", content.getValue("format"))
                put("schemaVersion", content.getValue("schemaVersion"))
                put("exportedAt", JsonPrimitive(Instant.ofEpochMilli(now).toString()))
                putAll(content)
            },
        )
        return ProgressExport(pretty.encodeToString(JsonObject.serializer(), document).toByteArray(), hash)
    }

    private fun QuestionStatEntity.toJson() = buildJsonObject {
        put("id", questionId)
        put("seen", seen)
        put("wrong", wrong)
        put("dontKnow", skipped)
        put("lastAnsweredAt", lastSeenAt)
        put("lastCorrect", lastCorrect)
        put("stabilityDays", stability)
        put("difficulty", difficulty)
    }

    companion object {
        const val FORMAT = "studypack-progress"
        const val SCHEMA_VERSION = 1

        private val pretty = Json { prettyPrint = true }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
