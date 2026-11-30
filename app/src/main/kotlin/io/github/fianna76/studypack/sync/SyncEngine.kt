package io.github.fianna76.studypack.sync

import io.github.fianna76.studypack.data.StudyRepository
import io.github.fianna76.studypack.data.db.SyncDao
import io.github.fianna76.studypack.data.db.SyncFileEntity
import io.github.fianna76.studypack.importing.ImportCoordinator
import io.github.fianna76.studypack.importing.ImportOutcome
import io.github.fianna76.studypack.importing.NoteLinking
import io.github.fianna76.studypack.importing.PackNotes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

/** How a sync run ended, and what the worker should do about it. */
sealed interface SyncOutcome {
    /** Sync is off or not filled in. */
    data object NotConfigured : SyncOutcome

    data class Done(val summary: String) : SyncOutcome

    /** Retrying cannot help (token rejected, wrong URL, a bug). */
    data class Failed(val message: String) : SyncOutcome

    /** A network or temporary problem: try again later. */
    data class Retry(val message: String) : SyncOutcome
}

/**
 * One sync: pull new and changed packs and notes PDFs from the folder's `packs/`, then push this
 * phone's progress to `devices/<device name>/progress.json` if it changed.
 *
 * Downloads go through [ImportCoordinator.importDownloaded], the same path as the Import button,
 * so every file is validated the same way. Nothing in the app is ever deleted because it left the
 * Drive folder. Runs never overlap, within one process.
 */
class SyncEngine(
    private val settings: SyncSettings,
    private val dao: SyncDao,
    private val repository: StudyRepository,
    private val importer: ImportCoordinator,
    private val exporter: ProgressExporter,
    private val downloadDir: File,
    private val remoteFor: (SyncConfig) -> SyncRemote = { DriveRelay(it.relayUrl, it.token) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    /** [finalAttempt]: the worker will not retry a temporary failure, so say so in the status. */
    suspend fun sync(finalAttempt: Boolean = false): SyncOutcome = lock.withLock {
        val config = settings.current()
        if (!config.isActive) return@withLock SyncOutcome.NotConfigured
        val outcome = try {
            run(config, remoteFor(config))
        } catch (e: RelayException) {
            when {
                e.isUnauthorised || e.isClientBug -> SyncOutcome.Failed(describe(e))
                else -> SyncOutcome.Retry(describe(e))
            }
        } catch (e: RelayConfigException) {
            SyncOutcome.Failed(describe(e))
        } catch (e: IOException) {
            SyncOutcome.Retry(describe(e))
        } catch (e: IllegalArgumentException) {
            // OkHttp rejects a URL it cannot parse.
            SyncOutcome.Failed(BAD_URL)
        }
        when (outcome) {
            is SyncOutcome.Done -> settings.recordResult(clock(), outcome.summary, failed = false)
            is SyncOutcome.Failed -> settings.recordResult(clock(), outcome.message, failed = true)
            is SyncOutcome.Retry -> settings.recordResult(
                clock(),
                outcome.message + if (finalAttempt) " Will try again at the next sync." else " Trying again soon.",
                failed = true,
            )
            SyncOutcome.NotConfigured -> Unit
        }
        outcome
    }

    private suspend fun run(config: SyncConfig, remote: SyncRemote): SyncOutcome {
        withContext(io) { downloadDir.listFiles()?.forEach { it.delete() } }
        val tally = Tally()

        // Pull
        val listed = withContext(io) { remote.list(PACKS_DIR) }.filter { isPack(it.name) || isPdf(it.name) }
        val known = dao.files().associateBy { it.driveFileId }
        val changed = listed.filter { file ->
            val row = known[file.id]
            row == null || row.modified != file.modified || row.size != file.size
        }
        // PDFs first, as the folder's owner asked; the import itself takes packs first, so notes
        // named in a pack's pack.notes attach to its module even when both arrive together.
        importAll(remote, changed.sortedBy { if (isPdf(it.name)) 0 else 1 }, tally)

        // Notes PDFs from earlier syncs that were waiting for their pack.
        val waiting = listed.filter { file -> known[file.id]?.let { it.waiting && it.modified == file.modified && it.size == file.size } == true }
        if (waiting.isNotEmpty()) {
            val packs = repository.allPacks().map { PackNotes(it.moduleCode, it.notes) }
            val modules = repository.modules().map { it.code }
            importAll(remote, waiting.filter { NoteLinking.moduleFor(it.name, packs, modules) != null }, tally)
        }

        // Push
        val export = exporter.export(config.deviceName, clock())
        if (export.hash != config.lastProgressHash) {
            withContext(io) { remote.put("$DEVICES_DIR/${config.deviceName}", PROGRESS_FILE, "application/json", export.bytes) }
            settings.setProgressHash(export.hash)
            tally.progressUploaded = true
        }
        return SyncOutcome.Done(tally.summary())
    }

    /** Downloads [files] in order, imports them as one batch, and records each one's outcome. */
    private suspend fun importAll(remote: SyncRemote, files: List<RemoteFile>, tally: Tally) {
        if (files.isEmpty()) return
        val downloads = mutableListOf<Pair<RemoteFile, File>>()
        for (file in files) {
            val bytes = try {
                withContext(io) { remote.get(file.id) }
            } catch (e: RelayException) {
                if (!e.isFileProblem) throw e
                record(file, error = if (e.code == RelayException.TOO_LARGE) "Too large for the relay (over 25 MB)." else "Not inside the sync folder.")
                tally.problems++
                continue
            }
            downloads += file to withContext(io) { saveDownload(bytes) }
        }
        val reports = try {
            importer.importDownloaded(downloads.map { (file, local) -> file.name to local })
        } finally {
            withContext(io) { downloads.forEach { it.second.delete() } }
        }
        downloads.zip(reports).forEach { (download, report) ->
            val file = download.first
            when (val outcome = report.outcome) {
                is ImportOutcome.PackImported -> {
                    record(file, importedAt = clock(), localPath = outcome.packId)
                    if (outcome.replacedVersion == null) tally.packsAdded++ else tally.packsUpdated++
                }
                is ImportOutcome.NotesImported -> {
                    record(file, importedAt = clock(), localPath = outcome.internalPath)
                    if (outcome.replaced) tally.notesUpdated++ else tally.notesAdded++
                }
                is ImportOutcome.KeptExisting -> record(file, importedAt = clock())
                ImportOutcome.WaitingForModule -> {
                    record(file, error = WAITING_FOR_PACK, waiting = true)
                    tally.waiting++
                }
                ImportOutcome.Cancelled -> {
                    record(file, error = "Not imported.")
                    tally.problems++
                }
                is ImportOutcome.Failed -> {
                    record(file, error = outcome.messages.joinToString(" ").take(MAX_ERROR_LENGTH))
                    tally.problems++
                }
            }
        }
    }

    /** Writes to a temporary name, then renames, so a half-written file is never imported. */
    private fun saveDownload(bytes: ByteArray): File {
        downloadDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val part = File(downloadDir, "$id.part")
        part.writeBytes(bytes)
        val done = File(downloadDir, "$id.download")
        if (!part.renameTo(done)) throw IOException("Could not save a downloaded file")
        return done
    }

    private suspend fun record(file: RemoteFile, importedAt: Long? = null, localPath: String? = null, error: String? = null, waiting: Boolean = false) {
        val previous = dao.files().firstOrNull { it.driveFileId == file.id }
        dao.upsert(
            SyncFileEntity(
                driveFileId = file.id,
                name = file.name,
                modified = file.modified,
                size = file.size,
                importedAt = importedAt ?: previous?.importedAt,
                localPath = localPath ?: previous?.localPath,
                lastError = error,
                waiting = waiting,
            ),
        )
    }

    private class Tally {
        var packsAdded = 0
        var packsUpdated = 0
        var notesAdded = 0
        var notesUpdated = 0
        var waiting = 0
        var problems = 0
        var progressUploaded = false

        fun summary(): String {
            val parts = listOfNotNull(
                count(packsAdded, "pack added", "packs added"),
                count(packsUpdated, "pack updated", "packs updated"),
                count(notesAdded, "notes PDF added", "notes PDFs added"),
                count(notesUpdated, "notes PDF updated", "notes PDFs updated"),
                count(waiting, "PDF waiting for its pack", "PDFs waiting for their packs"),
                count(problems, "file not imported", "files not imported"),
                "progress uploaded".takeIf { progressUploaded },
            )
            return if (parts.isEmpty()) "Up to date" else parts.joinToString(", ").replaceFirstChar { it.titlecase(Locale.ROOT) }
        }

        private fun count(n: Int, one: String, many: String) = if (n == 0) null else "$n ${if (n == 1) one else many}"
    }

    companion object {
        const val PACKS_DIR = "packs"
        const val DEVICES_DIR = "devices"
        const val PROGRESS_FILE = "progress.json"
        const val WAITING_FOR_PACK = "Waiting for a pack that lists this PDF in pack.notes (or name it starting with the module code)."
        private const val MAX_ERROR_LENGTH = 500
        private const val BAD_URL = "That URL isn't the relay. Check it starts with https:// and ends in /exec."

        /** Process-wide: a scheduled run and a "Sync now" run never overlap. */
        private val lock = Mutex()

        fun isPack(name: String) = name.lowercase(Locale.ROOT).endsWith(".studypack.json")

        fun isPdf(name: String) = name.lowercase(Locale.ROOT).endsWith(".pdf")

        /** A plain-English message for the settings screen. Never includes the URL or token. */
        fun describe(e: Throwable): String = when (e) {
            is RelayException -> when {
                e.isUnauthorised -> "Token rejected."
                e.isClientBug -> "The relay rejected the request (${e.code})."
                else -> "The relay had a problem (${e.code.take(120)})."
            }
            is RelayConfigException -> "That URL isn't the relay. Check it ends in /exec."
            is IllegalArgumentException -> BAD_URL
            is java.net.UnknownHostException -> "No connection to the relay."
            is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "The relay took too long to answer."
            is IOException -> "Couldn't reach the relay${e.message?.takeIf { it.startsWith("HTTP") }?.let { " ($it)" } ?: ""}."
            else -> "Sync failed."
        }
    }
}
