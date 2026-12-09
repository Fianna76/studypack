package io.github.fianna76.studypack.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.fianna76.studypack.quiz.PackParser
import io.github.fianna76.studypack.quiz.QuestionKey
import io.github.fianna76.studypack.quiz.QuizScore
import io.github.fianna76.studypack.quiz.StudyPack
import io.github.fianna76.studypack.quiz.TopicScore
import io.github.fianna76.studypack.testing.TestGraph
import io.github.fianna76.studypack.testing.TestPacks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StudyRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val graph by lazy { TestGraph(tmp.newFolder("app")) }
    private val repository get() = graph.repository

    @After
    fun tearDown() = graph.close()

    private fun pack(json: String = TestPacks.json()): StudyPack = checkNotNull(PackParser.parse(json).pack)

    private fun score(correct: Int, answered: Int) = QuizScore(total = answered, answered = answered, correct = correct, perTopic = listOf(TopicScore("a", "Topic A", correct, answered)))

    @Test
    fun savedPackComesBackInFileOrder() = runBlocking {
        repository.savePack(pack())
        val content = repository.quizContent(listOf("test-pack"))
        assertEquals(listOf("a-1", "a-2", "b-1", "b-2"), content.questions.map { it.id })
        assertEquals(mapOf("a" to "Topic A", "b" to "Topic B"), content.topicNames)
        val q = content.questions.first()
        assertEquals(listOf("Wrong one for a-1", "Wrong two for a-1", "Wrong three for a-1"), q.distractors)
        assertEquals("Say a-1", q.sayIt)
    }

    @Test
    fun diagramsAreSavedWithThePackAndResolvedForQuestions() = runBlocking {
        val bytes = File("src/main/assets/sample/demo.studypack.json").readBytes()
        val sample = checkNotNull(PackParser.parse(bytes).pack)
        repository.savePack(sample)
        assertTrue(repository.hasDiagrams(sample.info.id))
        val content = repository.quizContent(listOf(sample.info.id))
        assertEquals(sample.diagrams.map { it.id }.toSet(), content.diagrams[sample.info.id]!!.keys)

        val options = content.questions.first { it.id == "rc-dg-001" }
        val resolved = checkNotNull(content.diagramsFor(options))
        assertEquals(4, resolved.options!!.size)
        assertEquals(false, resolved.optionCaptions)
        val masked = checkNotNull(content.diagramsFor(content.questions.first { it.id == "opamp-dg-002" })).prompt!!
        assertEquals("?", masked.elements.first { it.id == "beta" }.label)
        assertNull(content.diagramsFor(content.questions.first { it.id == "ohm-001" }))

        // Memorisation items and the questions made from them survive storage.
        assertTrue(repository.hasMemorise(sample.info.id))
        assertEquals(sample.memorise, repository.memoriseItems(listOf(sample.info.id)).map { it.second })
        val generated = content.questions.first { it.id == "mem-cmrr-fwd" }
        assertEquals("cmrr", generated.memoriseId)
        assertTrue(generated.isMemorisation)

        repository.deletePack(sample.info.id)
        assertTrue(repository.quizContent(listOf(sample.info.id)).diagrams.isEmpty())
        assertEquals(false, repository.hasDiagrams(sample.info.id))
    }

    @Test
    fun answersFollowTheWeakSpotRule() = runBlocking {
        repository.savePack(pack())
        val key = QuestionKey("test-pack", "a-1")
        repository.recordAnswer(key, correct = false, tutorMode = true)
        repository.recordAnswer(key, correct = false, tutorMode = false)
        repository.recordAnswer(key, correct = true, tutorMode = false)
        assertEquals(2, repository.history(listOf("test-pack"))[key]?.wrong)
        repository.recordAnswer(key, correct = true, tutorMode = true)
        val history = repository.history(listOf("test-pack"))[key]!!
        assertEquals(4, history.seen)
        assertEquals(1, history.wrong)
        assertEquals(true, history.lastCorrect)
    }

    @Test
    fun reimportKeepsHistoryForUnchangedIds() = runBlocking {
        repository.savePack(pack())
        repository.recordAnswer(QuestionKey("test-pack", "a-1"), correct = false, tutorMode = true)
        repository.recordAnswer(QuestionKey("test-pack", "b-2"), correct = false, tutorMode = true)
        repository.savePack(pack(TestPacks.json(version = "1.1.0", questionIds = listOf("a-1", "b-3"))))
        val history = repository.history(listOf("test-pack"))
        assertEquals(1, history[QuestionKey("test-pack", "a-1")]?.wrong)
        // Stats for removed questions are left alone (harmless) until the pack is deleted.
        assertEquals(1, history[QuestionKey("test-pack", "b-2")]?.wrong)
        assertEquals(listOf("a-1", "b-3"), repository.quizContent(listOf("test-pack")).questions.map { it.id })
        assertEquals("1.1.0", repository.pack("test-pack")?.version)
    }

    @Test
    fun deletingAPackRemovesItsHistoryAndEmptyModule() = runBlocking {
        repository.savePack(pack())
        repository.recordAnswer(QuestionKey("test-pack", "a-1"), correct = false, tutorMode = true)
        repository.deletePack("test-pack")
        assertTrue(repository.history(listOf("test-pack")).isEmpty())
        assertNull(repository.pack("test-pack"))
        assertTrue(repository.observeModules().first().isEmpty())
        assertTrue(repository.modules().isEmpty())
    }

    @Test
    fun moduleWithNotesSurvivesPackDeletion() = runBlocking {
        repository.savePack(pack())
        val path = graph.files.newNotePath()
        graph.files.store(File(tmp.root, "n.pdf").apply { writeText("%PDF") }, path)
        val id = repository.saveNote("TEST101", null, "n.pdf", "Notes", path, 3, replacing = null)
        repository.deletePack("test-pack")
        val module = repository.observeModules().first().single()
        assertEquals(0, module.packCount)
        assertEquals(1, module.noteCount)
        repository.deleteNote(id)
        assertTrue(repository.observeModules().first().isEmpty())
        assertTrue(!graph.files.file(path).exists())
    }

    @Test
    fun scoresShowOnModulesAndPacks() = runBlocking {
        repository.savePack(pack())
        repository.savePack(pack(TestPacks.json(packId = "other-pack")))
        graph.now = 10
        repository.saveSession("TEST101", 0, "BENCH_DEMO", false, listOf("test-pack"), score(9, 10), seed = 1)
        graph.now = 20
        repository.saveSession("TEST101", 0, "WARM_UP", false, listOf("test-pack", "other-pack"), score(1, 2), seed = 2)
        assertEquals(50, repository.observeModules().first().single().lastPercent)
        val packs = repository.observePacks("TEST101").first().associateBy { it.id }
        assertEquals(90, packs.getValue("test-pack").bestPercent)
        assertEquals(50, packs.getValue("test-pack").lastPercent)
        assertEquals(50, packs.getValue("other-pack").bestPercent)
        assertEquals(4, packs.getValue("test-pack").questionCount)
    }

    @Test
    fun topicsMergeAcrossPacksInModuleOrder() = runBlocking {
        repository.savePack(pack())
        repository.savePack(pack(TestPacks.json(packId = "other-pack")))
        val content = repository.quizContent(listOf("test-pack", "other-pack"))
        assertEquals(listOf("a", "b"), content.topics.map { it.id })
        assertEquals(8, content.questions.size)
        assertEquals("test-pack", content.questions.first().packId)
    }

    @Test
    fun deletingAPackRemovesScoresThatWereOnlyAboutIt() = runBlocking {
        repository.savePack(pack())
        repository.savePack(pack(TestPacks.json(packId = "other-pack")))
        graph.now = 10
        repository.saveSession("TEST101", 0, "BENCH_DEMO", false, listOf("other-pack"), score(2, 4), seed = 1)
        graph.now = 20
        repository.saveSession("TEST101", 0, "BENCH_DEMO", false, listOf("test-pack", "other-pack"), score(3, 4), seed = 2)
        graph.now = 30
        repository.saveSession("TEST101", 0, "WARM_UP", false, listOf("test-pack"), score(4, 4), seed = 3)
        assertEquals(100, repository.observeModules().first().single().lastPercent)

        repository.deletePack("test-pack")
        // The test-pack-only score is gone; the mixed session still counts as the latest.
        assertEquals(75, repository.observeModules().first().single().lastPercent)
        val other = repository.observePacks("TEST101").first().single()
        assertEquals(75, other.bestPercent)

        // Re-importing the pack does not bring its old score back.
        repository.savePack(pack())
        val reimported = repository.observePacks("TEST101").first().first { it.id == "test-pack" }
        assertEquals(75, reimported.bestPercent)
        assertEquals(75, reimported.lastPercent)
    }

    @Test
    fun deletingAModuleRemovesEverythingInIt() = runBlocking {
        repository.savePack(pack())
        repository.savePack(pack(TestPacks.json(packId = "other-pack")))
        repository.savePack(pack(TestPacks.json(packId = "keep-pack", moduleCode = "KEEP200")))
        repository.recordAnswer(QuestionKey("test-pack", "a-1"), correct = false, tutorMode = true)
        repository.recordAnswer(QuestionKey("keep-pack", "a-1"), correct = false, tutorMode = true)
        repository.saveSession("TEST101", 0, "BENCH_DEMO", false, listOf("test-pack"), score(1, 2), seed = 1)
        repository.saveSession("KEEP200", 0, "BENCH_DEMO", false, listOf("keep-pack"), score(2, 2), seed = 2)
        val path = graph.files.newNotePath()
        graph.files.store(File(tmp.root, "n.pdf").apply { writeText("%PDF") }, path)
        repository.saveNote("TEST101", null, "n.pdf", "Notes", path, 3, replacing = null)

        repository.deleteModule("TEST101")

        val modules = repository.observeModules().first()
        assertEquals(listOf("KEEP200"), modules.map { it.code })
        assertEquals(100, modules.single().lastPercent)
        assertNull(repository.pack("test-pack"))
        assertNull(repository.pack("other-pack"))
        assertTrue(repository.quizContent(listOf("test-pack", "other-pack")).questions.isEmpty())
        assertTrue(repository.history(listOf("test-pack")).isEmpty())
        assertEquals(1, repository.history(listOf("keep-pack")).size)
        assertTrue(repository.observeNotes("TEST101").first().isEmpty())
        assertTrue(!graph.files.file(path).exists())
        assertEquals(listOf("KEEP200"), repository.modules().map { it.code })

        // Importing the module again starts from scratch: no old score.
        repository.savePack(pack())
        assertNull(repository.observeModules().first().first { it.code == "TEST101" }.lastPercent)
    }

    @Test
    fun skipsAreCountedPerPackUntilAnsweredRight() = runBlocking {
        repository.savePack(pack())
        repository.savePack(pack(TestPacks.json(packId = "other-pack")))
        repository.recordSkip(QuestionKey("test-pack", "a-1"))
        repository.recordSkip(QuestionKey("test-pack", "a-1"))
        repository.recordSkip(QuestionKey("test-pack", "b-2"))
        repository.recordSkip(QuestionKey("other-pack", "a-1"))
        val history = repository.history(listOf("test-pack"))
        assertEquals(2, history[QuestionKey("test-pack", "a-1")]?.skipped)
        assertEquals(0, history[QuestionKey("test-pack", "a-1")]?.wrong)
        var packs = repository.observePacks("TEST101").first().associateBy { it.id }
        assertEquals(2, packs.getValue("test-pack").markedForRevision)
        assertEquals(1, packs.getValue("other-pack").markedForRevision)

        repository.recordAnswer(QuestionKey("test-pack", "a-1"), correct = true, tutorMode = false)
        // A question removed in a newer version no longer counts, though its history is kept.
        repository.savePack(pack(TestPacks.json(version = "1.1.0", questionIds = listOf("a-1", "a-2", "b-1"))))
        packs = repository.observePacks("TEST101").first().associateBy { it.id }
        assertEquals(0, packs.getValue("test-pack").markedForRevision)
    }

    @Test
    fun sessionsRecordSkips() = runBlocking {
        repository.savePack(pack())
        repository.saveSession("TEST101", 0, "BENCH_DEMO", false, listOf("test-pack"), score(1, 3).copy(skipped = 1), seed = 1)
        val session = graph.database.statsDao().observeSessions("TEST101").first().single()
        assertEquals(1, session.skipped)
        assertEquals(3, session.answered)
    }
}

