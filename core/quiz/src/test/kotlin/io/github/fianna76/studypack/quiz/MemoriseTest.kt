package io.github.fianna76.studypack.quiz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MemoriseTest {

    private val result = PackParser.parse(javaClass.getResource("/fixtures/memorise.studypack.json")!!.readText())
    private val pack = result.pack!!

    @Test
    fun `reads good items and warns about bad ones`() {
        assertEquals(listOf("tcp", "udp", "ip", "dns", "ohm", "ohm-r", "osi", "rx-mix", "rx-whole"), pack.memorise.map { it.id })
        assertTrue(result.warnings.any { "bad-kind" in it.message })
        assertTrue(result.warnings.any { "short-seq" in it.message })
        assertTrue(result.errors.isEmpty())
        val tcp = pack.memorise.first()
        assertEquals(MemoriseKind.ACRONYM, tcp.kind)
        assertEquals("net", tcp.topicId)
        assertEquals("rx", pack.memorise.first { it.id == "rx-mix" }.cueDiagram?.diagram)
    }

    @Test
    fun `items round-trip through storage`() {
        pack.memorise.forEach { assertEquals(it, Memorise.decode(Memorise.encode(it))) }
    }

    @Test
    fun `an item may carry a longer explanation for when the run is paused`() {
        val json = """{"format":"studypack-mcq","schemaVersion":1,
            "pack":{"id":"x","title":"X","moduleCode":"X101","moduleName":"X","version":"1.0.0","created":"2026-12-10"},
            "topics":[{"id":"t","name":"T"}],"questions":[],
            "memorise":[
              {"id":"a","kind":"term","topic":"t","cue":"Pole","reveal":"Where H(z) is infinite","explain":"Peaks near poles.\n\nKeep them inside the circle."},
              {"id":"b","kind":"term","topic":"t","cue":"Zero","reveal":"Where H(z) is zero","explain":"${"x".repeat(1300)}"}]}"""
        val r = PackParser.parse(json)
        val items = r.pack!!.memorise
        assertEquals("Peaks near poles.\n\nKeep them inside the circle.", items.first { it.id == "a" }.explain)
        assertEquals(2, items.size)
        assertTrue(r.warnings.any { "\"b\"" in it.message && "explanation" in it.message })
        items.forEach { assertEquals(it, Memorise.decode(Memorise.encode(it))) }
    }

    @Test
    fun `acronyms are asked one way, with wrong answers that keep the initials`() {
        val qs = pack.questions.filter { it.memoriseId == "tcp" }
        assertEquals(listOf("mem-tcp-fwd"), qs.map { it.id })
        val fwd = qs.single()
        assertEquals("What does TCP stand for?", fwd.prompt)
        assertEquals("Transmission Control Protocol", fwd.correct)
        assertEquals(3, fwd.distractors.toSet().size)
        assertTrue(fwd.distractors.none { it.equals(fwd.correct, ignoreCase = true) })
        assertTrue(fwd.distractors.all { d -> d.split(' ').map { it[0] } == listOf('T', 'C', 'P') })
        assertNull(fwd.variantGroup)
        assertTrue(fwd.isMemorisation)
        assertFalse(fwd.isCalculation)
        assertTrue(Question.MEMORISATION_TAG in fwd.tags && "acronym" in fwd.tags)
    }

    @Test
    fun `lookalikes keep small words and need something to swap`() {
        val got = Memorise.lookalikes("Department of Defense", pack.memorise, Random(1))!!
        assertTrue(got.all { d -> d.split(' ').let { it.size == 3 && it[0][0] == 'D' && it[1] == "of" && it[2][0] == 'D' } })
        assertNull(Memorise.lookalikes("of the", pack.memorise, Random(1)))
    }

    @Test
    fun `authored distractors are used`() {
        val ohm = pack.questions.first { it.id == "mem-ohm-fwd" }
        assertEquals("\$V = IR\$", ohm.correct)
        assertEquals(listOf("\$V = I/R\$", "\$V = R/I\$", "\$V = I^2 R\$"), ohm.distractors)
        // Only one formula item, so no reverse question.
        assertNull(pack.questions.firstOrNull { it.id == "mem-ohm-rev" })
    }

    @Test
    fun `sequences make next, step and order questions`() {
        val qs = pack.questions.filter { it.memoriseId == "osi" && it.id.startsWith("mem-") }
        assertEquals(6, qs.count { it.variantGroup == "mem-osi-next" })
        assertEquals(7, qs.count { it.variantGroup == "mem-osi-step" })
        assertEquals(4, qs.count { it.variantGroup == "mem-osi-order" })
        val order = qs.single { it.id == "mem-osi-order-1" }
        assertEquals("Physical → Data link → Network → Transport", order.correct)
        assertEquals(3, order.distractors.toSet().size)
        assertFalse(order.correct in order.distractors)
        val next = qs.first { it.id == "mem-osi-next-1" }
        assertEquals("Data link", next.correct)
        assertFalse("Physical" in next.distractors)
        // Every generated question is valid: 3 distinct distractors, none equal to the answer.
        pack.questions.filter { it.id.startsWith("mem-") }.forEach { q ->
            assertEquals(q.id, 3, q.distractors.map { it.lowercase() }.toSet().size)
            assertFalse(q.id, q.correct.lowercase() in q.distractors.map { it.lowercase() })
        }
    }

    @Test
    fun `diagram items carry their diagrams`() {
        val part = pack.questions.single { it.id == "mem-rx-mix-fwd" }
        assertEquals(listOf("mix"), part.diagrams?.prompt?.mask)
        assertEquals("Mixer", part.correct)
        val whole = pack.questions.single { it.id == "mem-rx-whole-fwd" }
        assertEquals("rx", whole.diagrams?.prompt?.diagram)
        assertEquals("Superhet receiver front end", whole.correct)
        assertTrue(QuizCategory.DIAGRAM.matches(whole))
    }

    @Test
    fun `authored links and categories filter the pool`() {
        val q1 = pack.questions.single { it.id == "q1" }
        assertEquals("osi", q1.memoriseId)
        val q2 = pack.questions.single { it.id == "q2" }
        assertTrue(q2.isCalculation)
        val noMem = SessionBuilder.filterPool(pack.questions, null, false, setOf(QuizCategory.MEMORISATION))
        assertEquals(listOf("q2"), noMem.map { it.id })
        val noCalc = SessionBuilder.filterPool(pack.questions, null, false, setOf(QuizCategory.CALCULATION))
        assertFalse(noCalc.any { it.id == "q2" })
        assertTrue(noCalc.any { it.id == "mem-osi-next-1" })
        val run = SessionBuilder.memorisationPool(pack.questions, setOf(SessionBuilder.memoriseKey("mem-test", "osi")))
        assertTrue(run.all { it.memoriseId == "osi" } && run.any { it.id == "q1" })
        // One question per variant group in a session.
        val session = SessionBuilder.build(run, QuizLength.EVERYTHING, emptyMap(), Random(1))
        assertEquals(4, session.size) // q1, then one each of next, step and order
    }

    @Test
    fun `generated questions are stable between imports`() {
        val again = PackParser.parse(javaClass.getResource("/fixtures/memorise.studypack.json")!!.readText()).pack!!
        assertEquals(pack.questions, again.questions)
    }

    @Test
    fun `a pack of only memorisation items imports`() {
        val text = javaClass.getResource("/fixtures/memorise.studypack.json")!!.readText()
        val noQuestions = text.substringBefore("\"questions\"").trimEnd().removeSuffix(",") + "\n}"
        val parsed = PackParser.parse(noQuestions)
        assertNotNull(parsed.errors.joinToString { it.message }, parsed.pack)
        assertTrue(parsed.pack!!.questions.isNotEmpty())
    }

    @Test
    fun `timeline repeats each item or cycles the set`() {
        val items = pack.memorise.take(2)
        val settings = MemoriseSettings(cueMs = 1000, revealMs = 2000, pauseMs = 500, repeats = 2)
        val inRow = MemorisePlan.frames(items, settings)
        assertEquals(listOf("tcp", "tcp", "tcp", "tcp", "tcp", "tcp", "udp"), inRow.take(7).map { it.item.id })
        assertEquals(listOf(MemoriseFrame.Phase.CUE, MemoriseFrame.Phase.REVEAL, MemoriseFrame.Phase.PAUSE), inRow.take(3).map { it.phase })
        assertEquals(2 * 2 * 3500L, MemorisePlan.totalMs(inRow))
        val cycled = MemorisePlan.frames(items, settings.copy(cycle = true))
        assertEquals(listOf("tcp", "udp", "tcp", "udp"), cycled.filter { it.phase == MemoriseFrame.Phase.CUE }.map { it.item.id })
        val osi = MemorisePlan.showing(pack.memorise.first { it.id == "osi" }, 1, settings.copy(pauseMs = 0))
        assertEquals(1 + 7 + 1, osi.size)
        assertEquals(6, osi[7].step)
    }

    @Test
    fun `skipping moves by item, not by showing, and jumps keep the round`() {
        val items = pack.memorise.filter { it.kind != MemoriseKind.SEQUENCE }.take(3)
        val settings = MemoriseSettings(cueMs = 1000, revealMs = 1000, pauseMs = 500, repeats = 3)
        val inRow = MemorisePlan.frames(items, settings) // A A A B B B C C C, 3 frames a showing
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 1), inRow.take(10).map { it.position })
        assertEquals(9, MemorisePlan.nextItem(inRow, 0))
        assertEquals(9, MemorisePlan.nextItem(inRow, 4))
        assertEquals(null, MemorisePlan.nextItem(inRow, 20))
        assertEquals(9, MemorisePlan.previousItem(inRow, 13)) // back to B's first showing
        assertEquals(0, MemorisePlan.previousItem(inRow, 9)) // already there: back to A
        assertEquals(18, MemorisePlan.frameOfItem(inRow, 2))
        assertEquals(21, MemorisePlan.frameOfItem(inRow, 2, repeat = 2)) // resuming C's second showing

        val cycled = MemorisePlan.frames(items, settings.copy(cycle = true)) // A B C A B C A B C
        assertEquals(3, MemorisePlan.nextItem(cycled, 1))
        assertEquals(12, MemorisePlan.frameOfItem(cycled, 1, repeat = 2))
        assertEquals(9, MemorisePlan.previousItem(cycled, 12))
        assertEquals(0, MemorisePlan.previousItem(cycled, 0))
    }

    @Test
    fun `changing the choices mid-run keeps the place`() {
        val run = listOf("A", "B", "C", "D", "E")
        // Drop D, add F: carry on from C, D gone, F at the end.
        assertEquals(MemorisePlan.Rearranged(listOf("A", "B", "C", "E", "F"), 2), MemorisePlan.rearrange(run, 2, listOf("A", "B", "C", "E", "F")))
        // The item on screen dropped: carry on from the next one still chosen.
        assertEquals(MemorisePlan.Rearranged(listOf("A", "B", "D", "E"), 2), MemorisePlan.rearrange(run, 2, listOf("A", "B", "D", "E")))
        // Nothing left after it: stop on the new items, or on the last one.
        assertEquals(MemorisePlan.Rearranged(listOf("A", "B", "X"), 2), MemorisePlan.rearrange(run, 4, listOf("A", "B", "X")))
        assertEquals(MemorisePlan.Rearranged(listOf("A", "B"), 1), MemorisePlan.rearrange(run, 4, listOf("A", "B")))
        // Only what comes after is reordered.
        assertEquals(MemorisePlan.Rearranged(listOf("A", "B", "E", "D", "C"), 1), MemorisePlan.rearrange(run, 1, run) { it.reversed() })
        assertNull(MemorisePlan.rearrange(run, 1, emptyList()))
    }
}
