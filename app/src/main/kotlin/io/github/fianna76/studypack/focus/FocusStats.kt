package io.github.fianna76.studypack.focus

import io.github.fianna76.studypack.data.SOURCE_ALARM
import io.github.fianna76.studypack.data.SOURCE_REELS
import io.github.fianna76.studypack.data.db.AnswerLogEntity
import io.github.fianna76.studypack.data.db.FocusBlockEntity
import io.github.fianna76.studypack.reels.ReelsDay

/** Right answers out of all, as a percentage (0 when there are none). */
data class Share(val hits: Int, val total: Int) {
    val percent: Int get() = if (total == 0) 0 else Math.round(hits * 100.0 / total).toInt()
    val isEmpty: Boolean get() = total == 0
}

/** One arm of the sound experiment: blocks with this sound, how often attention was on task, and answers during them. */
data class SoundArm(val sound: FocusSound, val blocks: Int, val minutes: Int, val onTask: Share, val finished: Share, val answers: Share)

data class FocusSummary(
    /** Minutes worked on each of the last [FocusStats.DAYS] days, oldest first (today last). */
    val minutesByDay: List<Int>,
    val blocks: Int,
    val finished: Share,
    val onTask: Share,
    val zonedOut: Int,
    val phone: Int,
    val reelsAttempts: Int,
    val reelsClosed: Int,
    val reelsContinued: Int,
    val reelsUnlocks: Int,
    val reelsMinutes: Int,
    /** Answers given at alarms and the Reels lock. */
    val gateAnswers: Share,
    val experiment: List<SoundArm>,
) {
    val totalMinutes: Int get() = minutesByDay.sum()
}

/** Sums for the focus dashboard, apart from Android so they can be tested. */
object FocusStats {

    const val DAYS = 7
    private const val DAY_MS = 86_400_000L

    /**
     * [blocks] and [answers] from at least the last [DAYS] days; [reelsDays] are past days plus today's, [today] the
     * epoch day now and [dayOf] the epoch day of a time. The sound experiment uses every block passed in.
     */
    fun summarize(
        blocks: List<FocusBlockEntity>,
        answers: List<AnswerLogEntity>,
        reelsDays: List<ReelsDay>,
        today: Long,
        dayOf: (Long) -> Long = { it / DAY_MS },
    ): FocusSummary {
        val first = today - DAYS + 1
        val recent = blocks.filter { dayOf(it.startedAt) >= first }
        val minutes = IntArray(DAYS)
        recent.forEach { block -> minutes[(dayOf(block.startedAt) - first).toInt().coerceIn(0, DAYS - 1)] += block.workedMinutes }
        val reviewed = recent.filter { it.finished != null }
        val reels = reelsDays.filter { it.day in first..today }
        val gate = answers.filter { (it.source == SOURCE_ALARM || it.source == SOURCE_REELS) && dayOf(it.answeredAt) >= first }
        return FocusSummary(
            minutesByDay = minutes.toList(),
            blocks = recent.size,
            finished = Share(reviewed.count { it.finished == "yes" }, reviewed.size),
            onTask = onTask(recent),
            zonedOut = recent.sumOf { it.probesOffTask },
            phone = recent.sumOf { it.probesPhone },
            reelsAttempts = reels.sumOf { it.attempts },
            reelsClosed = reels.sumOf { it.closed },
            reelsContinued = reels.sumOf { it.continued },
            reelsUnlocks = reels.sumOf { it.unlocks },
            reelsMinutes = (reels.sumOf { it.watchedMs } / 60_000).toInt(),
            gateAnswers = Share(gate.count { it.correct }, gate.size),
            experiment = experiment(blocks, answers),
        )
    }

    /** The sound experiment's arms (silence first), from blocks run with it on; empty if there were none. */
    fun experiment(blocks: List<FocusBlockEntity>, answers: List<AnswerLogEntity>): List<SoundArm> {
        val trial = blocks.filter { it.experiment }
        if (trial.isEmpty()) return emptyList()
        return trial.groupBy { FocusSound.of(it.sound) }.entries
            .sortedBy { it.key.ordinal }
            .map { (sound, arm) ->
                val during = answers.filter { a -> arm.any { a.answeredAt in it.startedAt..it.endedAt } }
                val reviewed = arm.filter { it.finished != null }
                SoundArm(
                    sound = sound,
                    blocks = arm.size,
                    minutes = arm.sumOf { it.workedMinutes },
                    onTask = onTask(arm),
                    finished = Share(reviewed.count { it.finished == "yes" }, reviewed.size),
                    answers = Share(during.count { it.correct }, during.size),
                )
            }
    }

    private fun onTask(blocks: List<FocusBlockEntity>) =
        Share(blocks.sumOf { it.probesOnTask }, blocks.sumOf { it.probesOnTask + it.probesOffTask + it.probesPhone })
}
