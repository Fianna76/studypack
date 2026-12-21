package io.github.fianna76.studypack.alarm

import kotlinx.coroutines.flow.Flow

/**
 * Where a run of questions keeps its state: the ringing alarm ([AlarmStore]), or the Instagram Reels lock
 * ([io.github.fianna76.studypack.reels.ReelsStore]). The question screen ([io.github.fianna76.studypack.ui.alarm.ChallengeViewModel])
 * works the same for both.
 */
interface ChallengeSource {
    /** The questions being asked now, or `null` when there are none to answer. */
    val active: Flow<ActiveAlarm?>

    suspend fun currentActive(): ActiveAlarm?

    /** Records one answer; returns the updated run (`null` if none is going). */
    suspend fun recordAnswer(right: Boolean): ActiveAlarm?

    /** Moves past a question without answering it. */
    suspend fun skipQuestion(): ActiveAlarm?

    /** The rules are met (or there is nothing to ask): ends the run. */
    suspend fun clearActive()
}
