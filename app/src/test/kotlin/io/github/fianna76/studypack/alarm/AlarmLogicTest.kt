package io.github.fianna76.studypack.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Calendar

class AlarmLogicTest {

    private val dublin = ZoneId.of("Europe/Dublin")

    // Wednesday 2 December 2026, 06:30.
    private val wednesdayMorning = ZonedDateTime.of(2026, 12, 2, 6, 30, 0, 0, dublin)

    @Test
    fun onceRingsLaterTodayOrTomorrow() {
        assertEquals(ZonedDateTime.of(2026, 12, 2, 7, 0, 0, 0, dublin), AlarmTimes.next(7, 0, emptySet(), wednesdayMorning))
        assertEquals(ZonedDateTime.of(2026, 12, 3, 6, 0, 0, 0, dublin), AlarmTimes.next(6, 0, emptySet(), wednesdayMorning))
        // The exact minute it is now has passed: tomorrow.
        assertEquals(ZonedDateTime.of(2026, 12, 3, 6, 30, 0, 0, dublin), AlarmTimes.next(6, 30, emptySet(), wednesdayMorning))
    }

    @Test
    fun repeatingRingsOnTheNextChosenDay() {
        // Weekdays at 06:00 on Wednesday morning after 06:00: Thursday.
        assertEquals(DayOfWeek.THURSDAY, AlarmTimes.next(6, 0, AlarmTimes.WEEKDAYS, wednesdayMorning).dayOfWeek)
        // Weekends only: Saturday 5 December.
        assertEquals(ZonedDateTime.of(2026, 12, 5, 9, 0, 0, 0, dublin), AlarmTimes.next(9, 0, AlarmTimes.WEEKEND, wednesdayMorning))
        // Wednesdays only, already past today: next week.
        assertEquals(ZonedDateTime.of(2026, 12, 9, 6, 0, 0, 0, dublin), AlarmTimes.next(6, 0, setOf(3), wednesdayMorning))
        // Wednesdays only, later today: today.
        assertEquals(ZonedDateTime.of(2026, 12, 2, 8, 15, 0, 0, dublin), AlarmTimes.next(8, 15, setOf(3), wednesdayMorning))
    }

    @Test
    fun clockChangesKeepTheWallClockTime() {
        // Clocks go forward at 01:00 on 29 March 2026 in Dublin; a 07:00 alarm is still at 07:00 local time.
        val saturday = ZonedDateTime.of(2026, 3, 28, 22, 0, 0, 0, dublin)
        val next = AlarmTimes.next(7, 0, emptySet(), saturday)
        assertEquals(7, next.hour)
        assertEquals(29, next.dayOfMonth)
        // A time that doesn't exist that night (01:30) moves forward rather than being lost.
        assertEquals(2, AlarmTimes.next(1, 30, emptySet(), saturday).hour)
    }

    @Test
    fun disabledAlarmHasNoNextTime() {
        assertNull(QuizAlarm(1, 7, 0, enabled = false).nextTrigger(wednesdayMorning))
        assertEquals(7, QuizAlarm(1, 7, 0).nextTrigger(wednesdayMorning)?.hour)
    }

    @Test
    fun rightAnswersTurnTheAlarmOff() {
        val rules = ChallengeRules(requiredCorrect = 3)
        var progress = ChallengeProgress()
        repeat(10) { progress = progress.record(false) }
        assertFalse("wrong answers never end it without a limit", progress.isComplete(rules))
        progress = progress.record(true).record(true)
        assertFalse(progress.isComplete(rules))
        progress = progress.record(true)
        assertTrue(progress.isComplete(rules))
        assertFalse(progress.endedByWrong(rules))
    }

    @Test
    fun wrongAnswersTurnItOffWhenThereIsALimit() {
        val rules = ChallengeRules(requiredCorrect = 5, maxWrong = 2)
        val progress = ChallengeProgress().record(true).record(false)
        assertFalse(progress.isComplete(rules))
        val ended = progress.record(false)
        assertTrue(ended.isComplete(rules))
        assertTrue(ended.endedByWrong(rules))
        assertEquals(ChallengeProgress(correct = 1, wrong = 2), ended)
    }

    @Test
    fun rulesAreKeptInRange() {
        val rules = ChallengeRules(listOf("a", "b", "a"), requiredCorrect = 0, maxWrong = -3).normalized()
        assertEquals(listOf("a", "b"), rules.packIds)
        assertEquals(1, rules.requiredCorrect)
        assertEquals(0, rules.maxWrong)
        assertEquals(ChallengeRules.MAX_COUNT, ChallengeRules(requiredCorrect = 999).normalized().requiredCorrect)
    }

    @Test
    fun setAlarmIntentDaysBecomeIsoDays() {
        val request = AlarmRequest.from(
            hour = 7,
            minute = 45,
            calendarDays = listOf(Calendar.SUNDAY, Calendar.MONDAY, Calendar.SATURDAY, 42),
            label = "  Exam day ",
        )
        assertEquals(setOf(7, 1, 6), request.days)
        assertEquals("Exam day", request.label)
        assertEquals(AlarmRequest(23, 59, emptySet(), ""), AlarmRequest.from(30, 75, null, null))
    }

    @Test
    fun recognisesARingingClockAlarm() {
        fun ringing(
            category: String? = "alarm",
            fullScreen: Boolean = true,
            pkg: String = "com.google.android.deskclock",
            ongoing: Boolean = false,
            vararg texts: String = arrayOf("Alarm", "07:00"),
        ) = ClockAlarmDetector.isRingingAlarm(pkg, OWN, category, fullScreen, texts.toList(), ongoing)

        assertTrue(ringing())
        assertTrue(ringing(pkg = "com.sec.android.app.clockpackage"))
        assertFalse("upcoming-alarm notifications have no full-screen intent", ringing(fullScreen = false))
        assertTrue("Samsung's Clock with the screen off: ongoing, no full-screen intent", ringing(pkg = "com.sec.android.app.clockpackage", fullScreen = false, ongoing = true))
        assertFalse("an ongoing upcoming-alarm notification", ringing(fullScreen = false, ongoing = true, texts = arrayOf("Upcoming alarm", "07:00")))
        assertFalse("snoozed", ringing(fullScreen = false, ongoing = true, texts = arrayOf("Alarm", "Snoozed until 07:10")))
        assertFalse("other categories", ringing(category = "reminder"))
        assertFalse("ongoing but not an alarm", ringing(category = "service", fullScreen = false, ongoing = true))
        assertFalse("timers ring the same way", ringing(texts = arrayOf("Timer", "Time's up")))
        assertFalse("StudyPack's own alarm", ringing(pkg = OWN))
        assertFalse("StudyPack's debug build", ringing(pkg = "$OWN.debug"))
    }

    @Test
    fun findsTheDismissButton() {
        assertEquals(1, ClockAlarmDetector.dismissActionIndex(listOf("Snooze", "Stop")))
        assertEquals(1, ClockAlarmDetector.dismissActionIndex(listOf("Snooze", "Dismiss")))
        assertEquals(0, ClockAlarmDetector.dismissActionIndex(listOf("Turn off", "Snooze 10 min")))
        // Unknown words, but one of two buttons is Snooze: the other one.
        assertEquals(0, ClockAlarmDetector.dismissActionIndex(listOf("Abschalten", "Snooze")))
        assertNull(ClockAlarmDetector.dismissActionIndex(listOf("Snooze")))
        assertNull(ClockAlarmDetector.dismissActionIndex(listOf("Foo", "Bar", "Baz")))
    }

    @Test
    fun studyPackStaysQuietWhileAGuardedAlarmPlaysItsOwnSound() {
        val keep = GuardSettings(enabled = true)
        assertTrue("the other app's sound is kept by default", keep.keepOtherAppSound)
        assertFalse(GuardedAlarms.shouldPlayOwnSound(keep, setOf("0|clock|1")))
        assertTrue("the Clock alarm was turned off, snoozed or timed out", GuardedAlarms.shouldPlayOwnSound(keep, emptySet()))
        assertTrue("the other alarm is silenced instead", GuardedAlarms.shouldPlayOwnSound(keep.copy(keepOtherAppSound = false), setOf("0|clock|1")))
        assertTrue("StudyPack's own alarms", GuardedAlarms.shouldPlayOwnSound(GuardSettings(enabled = false), setOf("0|clock|1")))
    }

    @Test
    fun guardTiming() {
        val on = GuardSettings(enabled = true)
        val clock = NextPhoneAlarm(1_000_000, "com.google.android.deskclock", "Clock")
        assertEquals(1_000_000 + GuardTiming.GRACE_MS, GuardTiming.fireAt(on, clock, OWN, now = 0))
        assertNull("guarding is off", GuardTiming.fireAt(GuardSettings(enabled = false), clock, OWN, now = 0))
        assertNull("no alarm due", GuardTiming.fireAt(on, null, OWN, now = 0))
        assertNull("StudyPack's own alarm", GuardTiming.fireAt(on, clock.copy(packageName = OWN), OWN, now = 0))
        assertNull("already rung for it", GuardTiming.fireAt(on, clock, OWN, now = 1_000_000 + GuardTiming.GRACE_MS))
        // An app Android can't name is still guarded.
        assertEquals(1_000_000 + GuardTiming.GRACE_MS, GuardTiming.fireAt(on, clock.copy(packageName = null), OWN, now = 0))
    }

    @Test
    fun guardedAlarmsAreTrackedUntilTheyStop() {
        GuardedAlarms.unknown()
        GuardedAlarms.ringing("a")
        GuardedAlarms.ringing("b")
        GuardedAlarms.stopped("a")
        assertEquals(setOf("b"), GuardedAlarms.ringing.value)
        // Losing the listener means not knowing: StudyPack then rings itself rather than risk silence.
        GuardedAlarms.unknown()
        assertTrue(GuardedAlarms.ringing.value.isEmpty())
    }
}

private const val OWN = "io.github.fianna76.studypack"
