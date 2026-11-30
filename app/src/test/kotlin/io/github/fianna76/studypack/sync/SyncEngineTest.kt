package io.github.fianna76.studypack.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import io.github.fianna76.studypack.quiz.QuestionKey
import io.github.fianna76.studypack.testing.TestGraph
import io.github.fianna76.studypack.testing.TestPacks
import io.github.fianna76.studypack.testing.TestPdfs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

/** A Drive folder in memory, recording what sync asked for. */
class FakeRemote : SyncRemote {
    private val files = linkedMapOf<String, Pair<RemoteFile, ByteArray>>()
    val downloads = mutableListOf<String>()
    val uploads = mutableListOf<Triple<String, String, ByteArray>>()
    var failWith: IOException? = null
    val getErrors = mutableMapOf<String, RelayException>()

    fun add(id: String, name: String, bytes: ByteArray, modified: Long = 1_000L) {
        files[id] = RemoteFile(id, name, if (name.endsWith(".pdf")) "application/pdf" else "application/json", bytes.size.toLong(), modified) to bytes
    }

    fun remove(id: String) {
        files.remove(id)
    }

    override fun ping(): String = "StudyPack Sync"

    override fun list(path: String): List<RemoteFile> {
        failWith?.let { throw it }
        return if (path == "packs") files.values.map { it.first } else emptyList()
    }

    override fun get(id: String): ByteArray {
        failWith?.let { throw it }
        getErrors[id]?.let { throw it }
        val (file, bytes) = files.getValue(id)
        downloads += file.name
        return bytes
    }

    override fun put(path: String, name: String, mimeType: String, bytes: ByteArray) {
        failWith?.let { throw it }
        uploads += Triple(path, name, bytes)
    }
}

@RunWith(AndroidJUnit4::class)
class SyncEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var graph: TestGraph
    private lateinit var settings: SyncSettings
    private lateinit var engine: SyncEngine
    private val remote = FakeRemote()
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var remoteCreated = 0

    @Before
    fun setUp() = runBlocking {
        graph = TestGraph(tmp.newFolder("app"))
        settings = SyncSettings(PreferenceDataStoreFactory.create(scope = storeScope) { File(tmp.root, "sync.preferences_pb") }, "test-phone")
        settings.save("https://example.invalid/exec", "test-token", "Test Phone", wifiOnly = true, enabled = true)
        engine = SyncEngine(
            settings = settings,
            dao = graph.database.syncDao(),
            repository = graph.repository,
            importer = graph.importer,
            exporter = ProgressExporter(graph.database.syncDao(), "1.5.0"),
            downloadDir = tmp.newFolder("sync"),
            remoteFor = { remoteCreated++; remote },
            clock = { graph.now },
        )
    }

    @After
    fun tearDown() {
        storeScope.cancel()
        graph.close()
    }

    private fun pack(version: String = "1.0.0", notes: List<String> = listOf("TEST101-test-overview.pdf"), packId: String = "test-pack") =
        TestPacks.json(packId = packId, version = version, notes = notes).toByteArray()

    private fun pdf(name: String): ByteArray {
        val file = TestPdfs.write(graph.context, File(tmp.newFolder(), name), List(2) { listOf("Page ${it + 1} text.") })
        return file.readBytes()
    }

    private fun sync() = runBlocking { engine.sync() }

    @Test
    fun aNewPackAndItsNotesAreDownloadedAndImportedPdfFirst() = runBlocking {
        remote.add("p1", "test.studypack.json", pack())
        remote.add("n1", "TEST101-test-overview.pdf", pdf("TEST101-test-overview.pdf"))

        val outcome = sync() as SyncOutcome.Done

        assertEquals(listOf("TEST101-test-overview.pdf", "test.studypack.json"), remote.downloads)
        assertEquals("1.0.0", graph.repository.pack("test-pack")!!.version)
        assertNotNull("the PDF named in pack.notes attached to the pack's module", graph.repository.noteByName("TEST101", "TEST101-test-overview.pdf"))
        assertTrue(outcome.summary, outcome.summary.startsWith("1 pack added, 1 notes PDF added"))
        val rows = graph.database.syncDao().files().associateBy { it.driveFileId }
        assertEquals("test-pack", rows.getValue("p1").localPath)
        assertTrue(rows.getValue("n1").localPath!!.startsWith("notes/"))
        assertTrue(rows.values.all { it.lastError == null && it.importedAt != null })
        assertEquals(false, settings.current().lastFailed)
    }

    @Test
    fun anUnchangedFileIsNotDownloadedAgainAndUnchangedProgressIsNotUploaded() {
        remote.add("p1", "test.studypack.json", pack())
        sync()
        assertEquals(1, remote.uploads.size)
        remote.downloads.clear()

        val outcome = sync() as SyncOutcome.Done

        assertEquals(emptyList<String>(), remote.downloads)
        assertEquals("nothing changed, so nothing uploaded", 1, remote.uploads.size)
        assertEquals("Up to date", outcome.summary)
    }

    @Test
    fun aChangedModifiedTimeOrSizeIsDownloadedAgain() = runBlocking {
        remote.add("p1", "test.studypack.json", pack())
        sync()
        val firstImport = graph.repository.pack("test-pack")!!.importedAt

        // Touched in Drive, same content: downloaded, and the same id and version change nothing.
        graph.now = 5_000L
        remote.add("p1", "test.studypack.json", pack(), modified = 2_000L)
        remote.downloads.clear()
        sync()
        assertEquals(listOf("test.studypack.json"), remote.downloads)
        assertEquals(firstImport, graph.repository.pack("test-pack")!!.importedAt)

        // A new version, saved later: replaces the pack, keeping history by question ID.
        graph.repository.recordAnswer(QuestionKey("test-pack", "a-1"), correct = false, tutorMode = false)
        remote.add("p1", "test.studypack.json", pack(version = "1.1.0"), modified = 3_000L)
        remote.downloads.clear()
        val outcome = sync() as SyncOutcome.Done
        assertEquals(listOf("test.studypack.json"), remote.downloads)
        assertEquals("1.1.0", graph.repository.pack("test-pack")!!.version)
        assertEquals(1, graph.repository.history(listOf("test-pack")).getValue(QuestionKey("test-pack", "a-1")).wrong)
        assertTrue(outcome.summary, outcome.summary.startsWith("1 pack updated"))
    }

    @Test
    fun anOlderVersionInDriveNeverReplacesANewerOne() = runBlocking {
        remote.add("p1", "test.studypack.json", pack(version = "2.0.0"))
        sync()
        remote.add("p2", "old.studypack.json", pack(version = "1.0.0"))
        sync()
        assertEquals("2.0.0", graph.repository.pack("test-pack")!!.version)
    }

    @Test
    fun aCorruptPackIsRecordedAndTheOthersStillImport() = runBlocking {
        remote.add("bad", "broken.studypack.json", "{\"format\": \"studypack-mcq\", ".toByteArray())
        remote.add("p1", "test.studypack.json", pack())

        val outcome = sync() as SyncOutcome.Done

        assertNotNull(graph.repository.pack("test-pack"))
        val problems = graph.database.syncDao().observeProblems().first()
        assertEquals(listOf("broken.studypack.json"), problems.map { it.name })
        assertTrue(problems.single().lastError!!.isNotBlank())
        assertTrue(outcome.summary, "1 file not imported" in outcome.summary)
        // Not retried until it changes.
        remote.downloads.clear()
        sync()
        assertEquals(emptyList<String>(), remote.downloads)
    }

    @Test
    fun aFileTheRelayCannotSendIsSkipped() = runBlocking {
        remote.add("big", "huge.pdf", ByteArray(10))
        remote.add("p1", "test.studypack.json", pack(notes = emptyList()))
        remote.getErrors["big"] = RelayException(RelayException.TOO_LARGE)

        assertTrue(sync() is SyncOutcome.Done)
        assertNotNull(graph.repository.pack("test-pack"))
        assertEquals("Too large for the relay (over 25 MB).", graph.database.syncDao().observeProblems().first().single().lastError)
    }

    @Test
    fun aPdfWithNoModuleWaitsForItsPack() = runBlocking {
        remote.add("n1", "lecture-notes.pdf", pdf("lecture-notes.pdf"))
        val first = sync() as SyncOutcome.Done
        assertTrue(first.summary, "1 PDF waiting for its pack" in first.summary)
        assertTrue(graph.database.syncDao().files().single().waiting)

        // Next time nothing has changed, so it is not downloaded again...
        remote.downloads.clear()
        sync()
        assertEquals(emptyList<String>(), remote.downloads)

        // ...until a pack that names it arrives.
        remote.add("p1", "test.studypack.json", pack(notes = listOf("lecture-notes.pdf")))
        sync()
        assertEquals(listOf("test.studypack.json", "lecture-notes.pdf"), remote.downloads)
        assertNotNull(graph.repository.noteByName("TEST101", "lecture-notes.pdf"))
        assertTrue(graph.database.syncDao().observeProblems().first().isEmpty())
    }

    @Test
    fun removingAPackFromDriveKeepsItInTheApp() = runBlocking {
        remote.add("p1", "test.studypack.json", pack())
        sync()
        remote.remove("p1")
        sync()
        assertNotNull(graph.repository.pack("test-pack"))
    }

    @Test
    fun progressIsUploadedToTheDeviceFolderKeyedByPackAndQuestion() = runBlocking {
        remote.add("p1", "test.studypack.json", pack())
        sync()
        graph.repository.recordAnswer(QuestionKey("test-pack", "a-1"), correct = true, tutorMode = false)
        graph.repository.recordSkip(QuestionKey("test-pack", "b-2"))

        val outcome = sync() as SyncOutcome.Done

        assertTrue(outcome.summary, outcome.summary.contains("progress uploaded", ignoreCase = true))
        val (path, name, bytes) = remote.uploads.last()
        assertEquals("devices/test-phone", path)
        assertEquals("progress.json", name)
        val doc = Json.parseToJsonElement(String(bytes)).jsonObject
        assertEquals("studypack-progress", doc["format"]!!.jsonPrimitive.content)
        assertEquals(1, doc["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals("test-phone", doc["device"]!!.jsonPrimitive.content)
        assertEquals("1.5.0", doc["appVersion"]!!.jsonPrimitive.content)
        val packEntry = doc["packs"]!!.jsonArray.single().jsonObject
        assertEquals("test-pack", packEntry["packId"]!!.jsonPrimitive.content)
        assertEquals("1.0.0", packEntry["packVersion"]!!.jsonPrimitive.content)
        val questions = packEntry["questions"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(1, questions.getValue("a-1").jsonObject["seen"]!!.jsonPrimitive.int)
        assertEquals(1, questions.getValue("b-2").jsonObject["dontKnow"]!!.jsonPrimitive.int)
    }

    @Test
    fun aRejectedTokenFailsWithoutRetrying() = runBlocking {
        remote.failWith = RelayException(RelayException.UNAUTHORISED)
        val outcome = sync()
        assertEquals(SyncOutcome.Failed("Token rejected."), outcome)
        assertTrue(SyncWorker.resultFor(outcome, 0) is ListenableWorker.Result.Failure)
        val config = settings.current()
        assertEquals("Token rejected.", config.lastResult)
        assertTrue(config.lastFailed)
    }

    @Test
    fun aNetworkErrorRetriesWithBackoffUpToFiveAttempts() = runBlocking {
        remote.failWith = UnknownHostException("script.google.com")
        val outcome = sync()
        assertTrue(outcome is SyncOutcome.Retry)
        assertTrue(SyncWorker.resultFor(outcome, 0) is ListenableWorker.Result.Retry)
        assertTrue(SyncWorker.resultFor(outcome, 3) is ListenableWorker.Result.Retry)
        assertTrue(SyncWorker.resultFor(outcome, 4) is ListenableWorker.Result.Failure)
        assertTrue(settings.current().lastResult!!.startsWith("No connection to the relay."))
        // The URL never appears in what is shown.
        assertTrue("example.invalid" !in settings.current().lastResult!!)

        remote.failWith = null
        assertTrue(sync() is SyncOutcome.Done)
        assertEquals(false, settings.current().lastFailed)
    }

    @Test
    fun aWrongUrlIsAConfigurationFailure() {
        remote.failWith = RelayConfigException("not JSON")
        val outcome = sync()
        assertTrue(outcome is SyncOutcome.Failed)
        assertTrue(SyncWorker.resultFor(outcome, 0) is ListenableWorker.Result.Failure)
    }

    @Test
    fun nothingHappensWhileSyncIsOff() = runBlocking {
        settings.setEnabled(false)
        remote.add("p1", "test.studypack.json", pack())
        assertEquals(SyncOutcome.NotConfigured, sync())
        assertEquals(0, remoteCreated)
        assertNull(graph.repository.pack("test-pack"))
        assertTrue(SyncWorker.resultFor(SyncOutcome.NotConfigured, 0) is ListenableWorker.Result.Success)
    }

    @Test
    fun aNewDeviceNameUploadsProgressAgain() = runBlocking {
        sync()
        assertEquals(1, remote.uploads.size)
        settings.save("https://example.invalid/exec", "test-token", "Tablet", wifiOnly = true, enabled = true)
        sync()
        assertEquals("devices/tablet", remote.uploads.last().first)
    }
}
