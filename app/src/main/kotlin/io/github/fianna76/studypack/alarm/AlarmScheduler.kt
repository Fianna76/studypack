package io.github.fianna76.studypack.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.getSystemService
import io.github.fianna76.studypack.MainActivity
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Puts quiz alarms into Android's own alarm schedule with [AlarmManager.setAlarmClock]: the same call the Clock app
 * uses, so they are exact, go off in Doze, show the alarm icon in the status bar and appear as the phone's next alarm.
 */
class AlarmScheduler(
    private val context: Context,
    private val store: AlarmStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** The phone's next alarm, whichever app set it. */
    private val nextPhoneAlarm: () -> NextPhoneAlarm? = { NextPhoneAlarm.read(context) },
    /** Starts ringing at once; false when Android doesn't allow it from where StudyPack is now. */
    private val ringDirectly: (AlarmSource, String) -> Boolean = { source, label -> AlarmService.ring(context, source, label) },
) {
    private val alarmManager: AlarmManager? = context.getSystemService()

    /** False on Android 12 when the user has taken away "Alarms & reminders"; alarms then cannot be set. */
    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager?.canScheduleExactAlarms() == true

    private fun now(): ZonedDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())

    /** Schedules every enabled alarm and cancels the rest (after a change, a reboot or a clock change), and the guard. */
    suspend fun rescheduleAll() {
        store.currentAlarms().forEach { schedule(it) }
        scheduleGuard(store.currentGuard())
    }

    /**
     * Rings [GuardTiming.GRACE_MS] after the phone's next alarm from another app ([GuardTiming]), or cancels that when
     * guarding is off or there is none. Returns when it will ring.
     *
     * An exact alarm rather than an alarm clock, so it isn't itself the phone's "next alarm", which would hide the
     * other app's. If StudyPack's own alarm is the next one, the other app's can't be seen until it has gone off;
     * the notification route still covers that one.
     */
    fun scheduleGuard(guard: GuardSettings): Long? {
        val manager = alarmManager ?: return null
        val next = nextPhoneAlarm()
        val at = GuardTiming.fireAt(guard, next, context.packageName, clock())
        if (at == null || next == null || !canScheduleExact()) {
            manager.cancel(guardPendingIntent(null))
            if (guard.enabled) {
                GuardLog.add(
                    context,
                    "Time guard not set: next phone alarm ${next?.let { "${java.time.Instant.ofEpochMilli(it.triggerAt)} by ${it.packageName}" } ?: "none"}" +
                        ", exact alarms ${if (canScheduleExact()) "allowed" else "NOT allowed"}",
                )
            }
            return null
        }
        manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, guardPendingIntent(next))
        GuardLog.add(context, "Time guard set for ${java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime()} (after ${next.packageName}'s alarm)")
        return at
    }

    /** Schedules [alarm] at its next time, or cancels it when it is off. Returns when it will go off. */
    fun schedule(alarm: QuizAlarm): ZonedDateTime? {
        val next = alarm.nextTrigger(now())
        val manager = alarmManager ?: return null
        if (next == null) {
            manager.cancel(firePendingIntent(alarm.id))
            return null
        }
        if (!canScheduleExact()) return null
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(next.toInstant().toEpochMilli(), showIntent()), firePendingIntent(alarm.id))
        return next
    }

    fun cancel(alarmId: Int) {
        alarmManager?.cancel(firePendingIntent(alarmId))
    }

    /**
     * Starts ringing straight away. That works while StudyPack is on screen ("Try it now") or exempt from background
     * limits (battery unrestricted). Otherwise it goes through an exact alarm, as a scheduled alarm does: Android
     * lets an app start its ringing service from one even in the background, which is not true of, say, a
     * notification listener noticing the Clock app's alarm. Android holds such an alarm back about 5 seconds.
     */
    fun ringNow(source: AlarmSource, label: String) {
        if (ringDirectly(source, label)) {
            GuardLog.add(context, "Ring now: started directly")
            return
        }
        GuardLog.add(context, "Ring now: Android held back a direct start, ringing through an exact alarm in a few seconds")
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(AlarmReceiver.ACTION_RING_NOW)
            .putExtra(AlarmReceiver.EXTRA_SOURCE, AlarmReceiver.encode(source))
            .putExtra(AlarmReceiver.EXTRA_LABEL, label)
        val manager = alarmManager
        if (manager == null || !canScheduleExact()) {
            // Without exact alarms, try the direct route (it works while StudyPack is in the foreground).
            context.sendBroadcast(intent)
            return
        }
        val operation = PendingIntent.getBroadcast(
            context,
            RING_NOW_REQUEST,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(clock() + RING_NOW_DELAY_MS, showIntent()), operation)
    }

    /** What tapping the phone's "next alarm" (status bar, quick settings) opens: the quiz alarms screen. */
    private fun showIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        SHOW_REQUEST,
        Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW_QUIZ_ALARMS),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun guardPendingIntent(next: NextPhoneAlarm?): PendingIntent = PendingIntent.getBroadcast(
        context,
        GUARD_REQUEST,
        Intent(context, AlarmReceiver::class.java)
            .setAction(AlarmReceiver.ACTION_GUARD)
            .putExtra(AlarmReceiver.EXTRA_PACKAGE, next?.packageName)
            .putExtra(AlarmReceiver.EXTRA_LABEL, next?.appName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun firePendingIntent(alarmId: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        alarmId,
        Intent(context, AlarmReceiver::class.java)
            .setAction(AlarmReceiver.ACTION_FIRE)
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        // Request codes: quiz alarms use their own IDs (1 and up).
        const val SHOW_REQUEST = -1
        const val RING_NOW_REQUEST = -2
        const val GUARD_REQUEST = -3
        const val RING_NOW_DELAY_MS = 200L
    }
}
