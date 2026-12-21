package io.github.fianna76.studypack.focus

import io.github.fianna76.studypack.data.SOURCE_QUIZ
import io.github.fianna76.studypack.data.SOURCE_REELS
import io.github.fianna76.studypack.data.db.AnswerLogEntity
import io.github.fianna76.studypack.data.db.FocusBlockEntity
import io.github.fianna76.studypack.reels.ReelsDay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import kotlin.random.Random

class FocusTest {

    private val minute = FocusTimer.MINUTE

    @Test
    fun blockRunsWorkReviewBreakReady() {
        val run = FocusTimer.start(FocusSettings(), "Laplace", "If phone, then note it", 0, Random(1))
        assertEquals(FocusPhase.WORK, run.phase)
        assertEquals(25 * minute, run.phaseEndsAt)
        assertEquals(25 * minute, run.remainingMs(0))

        val review = FocusTimer.endWork(run, 25 * minute)
        assertEquals(FocusPhase.REVIEW, review.phase)
        assertEquals(25, FocusTimer.workedMinutes(review, 26 * minute))

        val rest = FocusTimer.startBreak(review, 26 * minute)
        assertEquals(FocusPhase.BREAK, rest.phase)
        assertEquals(31 * minute, rest.phaseEndsAt)
        assertEquals(FocusPhase.READY, FocusTimer.endBreak(rest).phase)
    }

    @Test
    fun pausesAreLeftOutOfWorkedTimeAndMoveTheEnd() {
        val run = FocusTimer.start(FocusSettings(probes = true), "t", "", 0, Random(2))
        val paused = FocusTimer.pause(run, 10 * minute)
        assertEquals("the countdown stands still", run.remainingMs(10 * minute), paused.remainingMs(15 * minute))
        val resumed = FocusTimer.resume(paused, 15 * minute)
        assertEquals(30 * minute, resumed.phaseEndsAt)
        assertEquals(run.probeTimes.map { it + 5 * minute }, resumed.probeTimes)
        assertEquals(15, FocusTimer.workedMinutes(resumed, 20 * minute))
    }

    @Test
    fun probesComeInsideTheBlockAwayFromItsEdges() {
        repeat(20) { seed ->
            val times = FocusTimer.probeTimes(0, 25 * minute, 2, Random(seed))
            assertEquals(2, times.size)
            assertTrue(times.all { it >= 3 * minute && it <= 22 * minute })
            assertTrue(times[0] < times[1])
        }
        assertTrue("too short for probes", FocusTimer.probeTimes(0, 5 * minute, 2, Random(0)).isEmpty())
    }

    @Test
    fun experimentSplitsSilenceAndNoise() {
        val settings = FocusSettings(sound = FocusSound.PINK.name, soundExperiment = true)
        val sounds = (0 until 40).map { FocusTimer.start(settings, "t", "", 0, Random(it)).sound }.toSet()
        assertEquals(setOf(FocusSound.SILENCE.name, FocusSound.PINK.name), sounds)
        val fromSilence = (0 until 40).map { FocusTimer.start(settings.copy(sound = FocusSound.SILENCE.name), "t", "", 0, Random(it)).sound }.toSet()
        assertEquals(setOf(FocusSound.SILENCE.name, FocusSound.BROWN.name), fromSilence)
    }

    @Test
    fun bedtimeCoversLateNightAndEarlyMorning() {
        assertFalse(FocusTimer.isPastBedtime(23 * 60, LocalTime.of(22, 59)))
        assertTrue(FocusTimer.isPastBedtime(23 * 60, LocalTime.of(23, 0)))
        assertTrue(FocusTimer.isPastBedtime(23 * 60, LocalTime.of(2, 30)))
        assertFalse(FocusTimer.isPastBedtime(23 * 60, LocalTime.of(7, 0)))
        assertFalse(FocusTimer.isPastBedtime(null, LocalTime.of(2, 30)))
    }

    @Test
    fun dashboardSumsTheWeekAndComparesSounds() {
        val day = 86_400_000L
        val today = 100L
        fun block(dayNo: Long, minutes: Int, sound: FocusSound, onTask: Int, off: Int, finished: String? = "yes") = FocusBlockEntity(
            startedAt = dayNo * day + 1000,
            endedAt = dayNo * day + 1000 + minutes * minute,
            plannedMinutes = 25,
            workedMinutes = minutes,
            task = "t",
            plan = "",
            finished = finished,
            parkNote = null,
            sound = sound.name,
            experiment = true,
            probesOnTask = onTask,
            probesOffTask = off,
            probesPhone = 0,
        )
        val blocks = listOf(
            block(today, 25, FocusSound.SILENCE, 2, 0),
            block(today - 1, 25, FocusSound.BROWN, 1, 1, finished = "no"),
            block(today - 20, 25, FocusSound.BROWN, 0, 2), // outside the week, still in the experiment
        )
        val answers = listOf(
            AnswerLogEntity(packId = "p", questionId = "a", answeredAt = today * day + 2000, correct = true, confidence = null, source = SOURCE_QUIZ),
            AnswerLogEntity(packId = "p", questionId = "b", answeredAt = today * day + 5000, correct = false, confidence = null, source = SOURCE_REELS),
        )
        val reels = listOf(ReelsDay(today, 10 * minute, 1, 4, 3, 1), ReelsDay(today - 9, 60 * minute, 5, 9, 0, 9))
        val summary = FocusStats.summarize(blocks, answers, reels, today)

        assertEquals(listOf(0, 0, 0, 0, 0, 25, 25), summary.minutesByDay)
        assertEquals(2, summary.blocks)
        assertEquals(Share(1, 2), summary.finished)
        assertEquals(Share(3, 4), summary.onTask)
        assertEquals(4, summary.reelsAttempts)
        assertEquals(10, summary.reelsMinutes)
        assertEquals(Share(0, 1), summary.gateAnswers)

        val (silence, brown) = summary.experiment
        assertEquals(FocusSound.SILENCE, silence.sound)
        assertEquals(Share(2, 2), silence.onTask)
        assertEquals("both answers fell in the silent block", Share(1, 2), silence.answers)
        assertEquals(2, brown.blocks)
        assertEquals(Share(1, 4), brown.onTask)
        assertEquals(25, Share(1, 4).percent)
    }
}
