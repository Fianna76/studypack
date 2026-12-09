package io.github.fianna76.studypack.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Exact alarms going off (a quiz alarm, [AlarmScheduler.ringNow], or the guard after another app's alarm) start
 * [AlarmService]; a reboot, a clock or time-zone change, an update or a change to the phone's next alarm puts the
 * alarms back into Android's schedule, and an alarm that was still ringing when the phone was switched off starts
 * ringing again.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // Start the service at once: Android allows it only for a short time after an exact alarm.
            ACTION_FIRE -> AlarmService.fire(context, intent.getIntExtra(EXTRA_ALARM_ID, 0))
            ACTION_RING_NOW -> {
                val source = decode(intent.getStringExtra(EXTRA_SOURCE)) ?: return
                val started = AlarmService.ring(context, source, intent.getStringExtra(EXTRA_LABEL).orEmpty())
                GuardLog.add(context, "Ring-now alarm went off: ${if (started) "ringing" else "Android did NOT let StudyPack start ringing"}")
            }
            ACTION_GUARD -> guard(context, intent.getStringExtra(EXTRA_PACKAGE), intent.getStringExtra(EXTRA_LABEL))
            // Another app's alarm was set, changed, snoozed or turned off: move the guard to match.
            AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> restore(context, resumeRinging = false)
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            -> restore(context, resumeRinging = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
        }
    }

    /** Another app's alarm went off a few seconds ago ([GuardTiming]): ring with the guard's rules. */
    private fun guard(context: Context, packageName: String?, appName: String?) {
        val container = (context.applicationContext as StudyPackApplication).container
        val pending = goAsync()
        container.applicationScope.launch {
            try {
                val guard = container.alarmStore.currentGuard()
                if (guard.enabled) {
                    val source = AlarmSource.System(packageName.orEmpty(), appName.orEmpty(), notificationKey = "")
                    // Carries on the same alarm if the notification route already started it.
                    val started = AlarmService.ring(context, source, appName ?: context.getString(R.string.alarm_ringing_title))
                    GuardLog.add(context, "Time guard went off for $packageName: ${if (started) "ringing" else "Android did NOT let StudyPack start ringing"}")
                }
                container.alarmScheduler.scheduleGuard(guard)
            } finally {
                pending.finish()
            }
        }
    }

    private fun restore(context: Context, resumeRinging: Boolean) {
        val container = (context.applicationContext as StudyPackApplication).container
        val pending = goAsync()
        container.applicationScope.launch {
            try {
                container.alarmScheduler.rescheduleAll()
                val active = container.alarmStore.currentActive()
                if (resumeRinging && active != null) {
                    if (System.currentTimeMillis() - active.startedAt < STALE_MS) {
                        // Switching the phone off does not turn an alarm off.
                        container.alarmScheduler.ringNow(active.source, active.label)
                    } else {
                        // Left from long ago (or restored from a backup onto a new phone).
                        container.alarmStore.clearActive()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "io.github.fianna76.studypack.alarm.FIRE"
        const val ACTION_RING_NOW = "io.github.fianna76.studypack.alarm.RING_NOW"
        const val ACTION_GUARD = "io.github.fianna76.studypack.alarm.GUARD"
        const val EXTRA_PACKAGE = "package"
        const val EXTRA_ALARM_ID = "alarm_id"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_LABEL = "label"

        /** After a reboot, an alarm that started ringing longer ago than this is not brought back. */
        private const val STALE_MS = 12 * 60 * 60 * 1000L

        private val json = Json { ignoreUnknownKeys = true }

        fun encode(source: AlarmSource): String = json.encodeToString(AlarmSource.serializer(), source)

        fun decode(text: String?): AlarmSource? = try {
            text?.let { json.decodeFromString(AlarmSource.serializer(), it) }
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
