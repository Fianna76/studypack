package io.github.fianna76.studypack.quiz

import io.github.fianna76.studypack.quiz.TestPacks.engineQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RecallTest {

    private val day = Recall.DAY_MS

    @Test
    fun recallIsNinetyPercentAfterStabilityDays() {
        assertEquals(0.9, Recall.retrievability(10.0, 10.0), 1e-9)
        assertEquals(1.0, Recall.retrievability(10.0, 0.0), 1e-9)
        assertEquals(10.0, Recall.intervalDays(10.0, 0.9), 1e-9)
        assertTrue(Recall.intervalDays(10.0, 0.8) > 10.0)
    }

    @Test
    fun rightAnswersStretchTheIntervalAndWrongOnesShrinkIt() {
        var h = QuestionHistory().record(correct = true, tutorMode = true, now = 0)
        val first = h.stability
        assertEquals(3.7145, first, 1e-9)
        h = h.record(correct = true, tutorMode = true, now = (first * day).toLong())
        assertTrue("stability grows on a right answer when due", h.stability > first * 2)
        val beforeLapse = h.stability
        val lapsed = h.record(correct = false, tutorMode = true, now = h.lastSeenAt!! + (beforeLapse * day).toLong())
        assertTrue(lapsed.stability < beforeLapse)
        assertEquals(Mastery.ATTEMPTED, Recall.mastery(lapsed))
    }

    @Test
    fun aGuessEarnsLessThanASureAnswer() {
        val start = QuestionHistory().record(correct = true, tutorMode = true, now = 0)
        val later = (start.stability * day).toLong()
        val guess = start.record(true, true, later, Confidence.GUESS)
        val plain = start.record(true, true, later)
        val sure = start.record(true, true, later, Confidence.SURE)
        assertTrue(guess.stability < plain.stability)
        assertTrue(plain.stability < sure.stability)
    }

    @Test
    fun secondRightAnswerTheSameDayDoesNotStretchTheMemory() {
        val once = QuestionHistory().record(correct = false, tutorMode = true, now = 0)
        val relearned = once.record(correct = true, tutorMode = true, now = 60_000)
        assertEquals(once.stability, relearned.stability, 1e-9)
    }

    @Test
    fun dueAndMastery() {
        val h = QuestionHistory().record(correct = true, tutorMode = true, now = 0)
        assertFalse(Recall.isDue(h, now = day))
        assertTrue(Recall.isDue(h, now = 5 * day))
        assertNull(Recall.dueAt(QuestionHistory()))
        assertEquals(Mastery.NOT_STARTED, Recall.mastery(null))
        assertEquals(Mastery.FAMILIAR, Recall.mastery(h))
        assertEquals(Mastery.MASTERED, Recall.mastery(h.copy(stability = 30.0)))
    }

    @Test
    fun dueSessionsAskOverdueQuestionsFirstWithTopicsMixed() {
        val pool = TestPacks.questions(topics = 3, perTopic = 4)
        val history = pool.mapIndexed { i, q ->
            // Half the questions were answered long ago (due), half just now (not due).
            q.key to QuestionHistory().record(true, true, now = if (i % 2 == 0) 0 else 99 * day)
        }.toMap()
        val now = 100 * day
        assertEquals(6, SessionBuilder.dueCount(pool, history, now))
        val session = SessionBuilder.build(pool, QuizLength.DUE, history, Random(3), now = now)
        assertEquals(6, session.size)
        assertTrue(session.all { Recall.isDue(history[it.question.key], now) })
        val topics = session.map { it.question.topicId }
        assertTrue("no topic twice in a row: $topics", topics.zipWithNext().none { (a, b) -> a == b })
    }

    @Test
    fun interleaveKeepsEveryQuestion() {
        val pool = TestPacks.questions(topics = 2, perTopic = 5)
        val mixed = SessionBuilder.interleave(pool)
        assertEquals(pool.toSet(), mixed.toSet())
        assertTrue(mixed.map { it.topicId }.zipWithNext().none { (a, b) -> a == b })
    }

    @Test
    fun gatesAskDueThenUnseenThenTheRestWithUnderstandingFirst() {
        val due = engineQuestion("due", "t")
        val fresh = engineQuestion("fresh", "t")
        val freshUnderstand = engineQuestion("fresh-u", "t").copy(level = "understand")
        val known = engineQuestion("known", "t")
        val now = 100 * day
        val history = mapOf(
            due.key to QuestionHistory().record(true, true, 0),
            known.key to QuestionHistory().record(true, true, now - 1000),
        )
        val order = SessionBuilder.gateOrder(listOf(known, fresh, freshUnderstand, due), history, now, Random(1)).map { it.question.id }
        assertEquals(listOf("due", "fresh-u", "fresh", "known"), order)
        val missed = mapOf(known.key to QuestionHistory().record(false, true, now - 1000))
        assertEquals("known", SessionBuilder.gateOrder(listOf(fresh, known), missed, now, Random(1), missesFirst = true).first().question.id)
    }

    @Test
    fun masteryCountsAndCalibration() {
        val pool = TestPacks.questions(topics = 1, perTopic = 4)
        val history = mapOf(
            pool[0].key to QuestionHistory().record(true, true, 0).copy(stability = 30.0),
            pool[1].key to QuestionHistory().record(true, true, 0).copy(stability = 10.0),
            pool[2].key to QuestionHistory().record(false, true, 0),
        )
        val counts = MasteryCounts.of(pool, history)
        assertEquals(4, counts.total)
        assertEquals(50, counts.percent)
        assertEquals(1, counts.count(Mastery.NOT_STARTED))
        val calibration = Calibration.of(listOf(Confidence.SURE to true, Confidence.SURE to false, Confidence.GUESS to true))
        assertEquals(50, calibration.percent(Confidence.SURE))
        assertEquals(100, calibration.percent(Confidence.GUESS))
        assertNull(calibration.percent(Confidence.UNSURE))
    }

    @Test
    fun packsCanSayWhyEachDistractorIsWrong() {
        val json = TestPacks.fixture("EE5105-ecg-amp.studypack.json")
        val pack = PackParser.parse(json).pack!!
        val q = pack.questions.first()
        val withWhy = q.copy(distractorWhy = listOf("a", "b", "c"))
        assertNull(withWhy.whyWrong(0))
        assertEquals("b", withWhy.whyWrong(2))
        assertNotNull(pack)
    }
}
