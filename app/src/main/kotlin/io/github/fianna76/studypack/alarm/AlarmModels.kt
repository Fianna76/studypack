package io.github.fianna76.studypack.alarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.ZonedDateTime

/**
 * What it takes to turn an alarm off: [requiredCorrect] right answers, or (when [maxWrong] is above 0)
 * [maxWrong] wrong answers, whichever comes first. Questions come from [packIds], or every pack when it is empty.
 */
@Serializable
data class ChallengeRules(
    val packIds: List<String> = emptyList(),
    val requiredCorrect: Int = DEFAULT_CORRECT,
    /** Wrong answers that also turn the alarm off; 0 means wrong answers never do. */
    val maxWrong: Int = 0,
) {
    /** The same rules with the counts brought into range. */
    fun normalized(): ChallengeRules = copy(
        packIds = packIds.distinct(),
        requiredCorrect = requiredCorrect.coerceIn(1, MAX_COUNT),
        maxWrong = maxWrong.coerceIn(0, MAX_COUNT),
    )

    companion object {
        const val DEFAULT_CORRECT = 3
        const val MAX_COUNT = 50
    }
}

/** Answers given so far to a ringing alarm's questions. */
@Serializable
data class ChallengeProgress(val correct: Int = 0, val wrong: Int = 0) {

    fun record(right: Boolean): ChallengeProgress = if (right) copy(correct = correct + 1) else copy(wrong = wrong + 1)

    /** Whether these answers turn the alarm off under [rules]. */
    fun isComplete(rules: ChallengeRules): Boolean =
        correct >= rules.requiredCorrect || (rules.maxWrong > 0 && wrong >= rules.maxWrong)

    /** Whether it was the wrong answers (not the right ones) that turned it off. */
    fun endedByWrong(rules: ChallengeRules): Boolean =
        correct < rules.requiredCorrect && rules.maxWrong > 0 && wrong >= rules.maxWrong
}

/** A sound StudyPack plays: a system alarm sound or an audio file picked by the user (a content URI). */
@Serializable
data class AlarmSound(val uri: String, val title: String)

/** One of StudyPack's own alarms. [days] holds ISO day numbers (1 = Monday … 7 = Sunday); empty means once. */
@Serializable
data class QuizAlarm(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val days: Set<Int> = emptySet(),
    val label: String = "",
    val enabled: Boolean = true,
    val rules: ChallengeRules = ChallengeRules(),
    /** What it plays; `null` is the phone's default alarm sound. */
    val sound: AlarmSound? = null,
) {
    val repeats: Boolean get() = days.isNotEmpty()

    /** When this alarm next goes off after [now] (`null` while it is switched off). */
    fun nextTrigger(now: ZonedDateTime): ZonedDateTime? = if (enabled) AlarmTimes.next(hour, minute, days, now) else null
}

/**
 * Guarding the phone's own alarms: when another app's alarm (the Clock app's, say) goes off, StudyPack rings too
 * and keeps ringing until [rules] are met. Needs notification access (see [ClockAlarmListener]).
 */
@Serializable
data class GuardSettings(
    val enabled: Boolean = false,
    /**
     * Let the other app's alarm keep playing its own sound (a Spotify song in the Clock app, say) while StudyPack stays
     * quiet; StudyPack only plays [sound] if that alarm stops (turned off, snoozed, timed out) before the questions are
     * done. When off, the other alarm is turned off at once and StudyPack plays [sound] instead.
     */
    val keepOtherAppSound: Boolean = true,
    val rules: ChallengeRules = ChallengeRules(),
    /** StudyPack's own sound for guarded alarms; `null` is the phone's default alarm sound. */
    val sound: AlarmSound? = null,
)

/** What started the alarm that is ringing now. */
@Serializable
sealed interface AlarmSource {
    /** One of StudyPack's own alarms. */
    @Serializable
    @SerialName("quiz")
    data class Quiz(val alarmId: Int) : AlarmSource

    /** Another app's alarm, seen through its notification. */
    @Serializable
    @SerialName("system")
    data class System(val packageName: String, val appName: String, val notificationKey: String) : AlarmSource

    /** "Try it now": [alarmId]'s rules, or the guard's when it is `null`. */
    @Serializable
    @SerialName("test")
    data class Test(val alarmId: Int? = null) : AlarmSource
}

/** The alarm ringing now: kept on disk so a restart (or a reboot) carries on ringing with the answers so far. */
@Serializable
data class ActiveAlarm(
    val source: AlarmSource,
    val label: String,
    val rules: ChallengeRules,
    val startedAt: Long,
    /** Seeds the question order, so the same questions come back after a restart. */
    val seed: Long,
    val progress: ChallengeProgress = ChallengeProgress(),
    /** Questions asked so far; the next one is at this position in the seeded order. */
    val asked: Int = 0,
    /** What StudyPack plays; `null` is the phone's default alarm sound. */
    val sound: AlarmSound? = null,
) {
    val isComplete: Boolean get() = progress.isComplete(rules)
}

/**
 * Other apps' alarms that StudyPack is guarding and that are still ringing (filled in by [ClockAlarmListener]). While
 * one is, and the guard keeps the other app's sound, StudyPack stays quiet and lets that sound play.
 */
object GuardedAlarms {
    private val keys = MutableStateFlow<Set<String>>(emptySet())

    val ringing: StateFlow<Set<String>> get() = keys

    fun ringing(key: String) = keys.update { it + key }

    fun stopped(key: String) = keys.update { it - key }

    /** The listener lost its connection: StudyPack can no longer tell, so it rings itself rather than risk silence. */
    fun unknown() {
        keys.value = emptySet()
    }

    /** Whether StudyPack should play its own sound now (rather than leave it to the other app's alarm). */
    fun shouldPlayOwnSound(guard: GuardSettings, othersRinging: Set<String>): Boolean =
        !(guard.enabled && guard.keepOtherAppSound && othersRinging.isNotEmpty())
}

/**
 * The time-based half of guarding other apps' alarms. Android says when the phone's next alarm is due, whichever app
 * set it ([NextPhoneAlarm]), so StudyPack can ring a few seconds after it without having to recognise that alarm's
 * notification. When the notification is recognised as well, StudyPack is already ringing by then and simply carries
 * on with the same alarm.
 */
object GuardTiming {
    /** How long after the other alarm StudyPack rings: after the notification route, so that one wins when it works. */
    const val GRACE_MS = 10_000L

    /** When to ring for [next], or `null`: guarding is off, no other alarm is due, or the next alarm is StudyPack's own. */
    fun fireAt(guard: GuardSettings, next: NextPhoneAlarm?, ownPackage: String, now: Long): Long? {
        if (!guard.enabled || next == null || next.packageName == ownPackage) return null
        return (next.triggerAt + GRACE_MS).takeIf { it > now }
    }
}

object AlarmTimes {

    /**
     * The first time at [hour]:[minute] strictly after [now] that falls on one of [days] (ISO numbers; empty means
     * any day). Clock changes are handled by [ZonedDateTime]: a time skipped by a DST jump moves forward.
     */
    fun next(hour: Int, minute: Int, days: Set<Int>, now: ZonedDateTime): ZonedDateTime {
        var candidate = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!candidate.isAfter(now)) candidate = candidate.plusDays(1)
        if (days.isEmpty()) return candidate
        repeat(7) {
            if (candidate.dayOfWeek.value in days) return candidate
            candidate = candidate.plusDays(1).withHour(hour).withMinute(minute)
        }
        return candidate
    }

    /** ISO day numbers in week order, starting on [firstDay]. */
    fun weekFrom(firstDay: DayOfWeek): List<Int> = (0 until 7).map { firstDay.plus(it.toLong()).value }

    val WEEKDAYS = setOf(1, 2, 3, 4, 5)
    val WEEKEND = setOf(6, 7)
    val EVERY_DAY = (1..7).toSet()
}
