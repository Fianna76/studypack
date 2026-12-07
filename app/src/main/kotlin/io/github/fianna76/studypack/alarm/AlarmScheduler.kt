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
) {
    private val alarmManager: AlarmManager? = context.getSystemService()

    /** False on Android 12 when the user has taken away "Alarms & reminders"; alarms then cannot be set. */
    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager?.canScheduleExactAlarms() == true

    private fun now(): ZonedDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())

    /** Schedules every enabled alarm and cancels the rest (after a change, a reboot or a clock change). */
    suspend fun rescheduleAll() {
        store.currentAlarms().forEach { schedule(it) }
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
     * Starts ringing straight away, through the same exact-alarm path as a scheduled alarm. Android lets an app start
     * its ringing service from an exact alarm even when it is in the background, which is not true of, say, a
     * notification listener noticing the Clock app's alarm.
     */
    fun ringNow(source: AlarmSource, label: String) {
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
        const val RING_NOW_DELAY_MS = 200L
    }
}
