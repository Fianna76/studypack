package io.github.fianna76.studypack.focus

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import io.github.fianna76.studypack.MainActivity
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps a focus session going while the app is closed: the countdown in a notification, the background noise, Do Not
 * Disturb during work, and the timed events (thought probes, the wrap-up warning, the end of work and of the break),
 * which wake it through exact alarms so they come on time with the screen off. It stops itself once no session is
 * going. Everything it does is worked out from [FocusStore], so it can be stopped and restarted at any time.
 */
class FocusService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as StudyPackApplication).container
    private val noise = NoisePlayer()
    private val mutex = Mutex()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground(null)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val probe = intent?.getStringExtra(EXTRA_PROBE)?.let { name -> ProbeAnswer.entries.firstOrNull { it.name == name } }
        scope.launch {
            if (probe != null) {
                container.focusController.answerProbe(probe)
                NotificationManagerCompat.from(this@FocusService).cancel(PROBE_ID)
            }
            update()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        noise.stop()
        scope.cancel()
        super.onDestroy()
    }

    /** Fires whatever is due, then sets sound, Do Not Disturb, the notification and the next wake-up to match. */
    private suspend fun update() = mutex.withLock {
        val store = container.focusStore
        val settings = store.currentSettings()
        var run = store.currentRun()
        if (run == null) {
            noise.stop()
            cancelWake()
            stopForegroundAndSelf()
            return@withLock
        }
        val now = System.currentTimeMillis()
        if (!run.isPaused) {
            when (run.phase) {
                FocusPhase.WORK -> when {
                    now >= run.phaseEndsAt -> {
                        run = store.updateRun { FocusTimer.endWork(it, now) } ?: return@withLock
                        chime()
                        alert(getString(R.string.focus_alert_work_done), run.task.ifEmpty { getString(R.string.focus_alert_work_done_body) })
                    }
                    run.probeTimes.firstOrNull()?.let { it <= now } == true -> {
                        run = store.updateRun { it.copy(probeTimes = it.probeTimes.drop(1), probePending = true) } ?: return@withLock
                        probe()
                    }
                    settings.wrapUpMinutes > 0 && !run.wrapUpShown && now >= run.phaseEndsAt - settings.wrapUpMinutes * FocusTimer.MINUTE -> {
                        run = store.updateRun { it.copy(wrapUpShown = true) } ?: return@withLock
                        alert(getString(R.string.focus_alert_wrap_up, settings.wrapUpMinutes), getString(R.string.focus_alert_wrap_up_body))
                    }
                }
                FocusPhase.BREAK -> if (now >= run.phaseEndsAt) {
                    run = store.updateRun { FocusTimer.endBreak(it) } ?: return@withLock
                    chime()
                    alert(getString(R.string.focus_alert_break_done), getString(R.string.focus_alert_break_done_body))
                }
                else -> Unit
            }
        }
        val working = run.phase == FocusPhase.WORK && !run.isPaused
        if (working) noise.play(FocusSound.of(run.sound), settings.volume) else noise.stop()
        setDoNotDisturb(working && settings.doNotDisturb)
        goForeground(run)
        scheduleWake(nextEvent(run, settings))
    }

    private fun nextEvent(run: FocusRun, settings: FocusSettings): Long? {
        if (run.isPaused) return null
        return when (run.phase) {
            FocusPhase.WORK -> listOfNotNull(
                run.phaseEndsAt,
                run.probeTimes.firstOrNull(),
                (run.phaseEndsAt - settings.wrapUpMinutes * FocusTimer.MINUTE).takeIf { settings.wrapUpMinutes > 0 && !run.wrapUpShown },
            ).minOrNull()
            FocusPhase.BREAK -> run.phaseEndsAt
            else -> null
        }
    }

    /** Do Not Disturb (priority only) during work, if allowed; the earlier setting is put back after. */
    private suspend fun setDoNotDisturb(on: Boolean) {
        val manager = getSystemService<NotificationManager>() ?: return
        if (!manager.isNotificationPolicyAccessGranted) return
        val run = container.focusStore.currentRun()
        try {
            if (on && run?.dndRestore == null) {
                val before = manager.currentInterruptionFilter
                if (before == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    container.focusStore.updateRun { it.copy(dndRestore = before) }
                }
            } else if (!on && run?.dndRestore != null) {
                manager.setInterruptionFilter(run.dndRestore)
                container.focusStore.updateRun { it.copy(dndRestore = null) }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Do Not Disturb not allowed", e)
        }
    }

    private fun scheduleWake(at: Long?) {
        val alarms = getSystemService<AlarmManager>() ?: return
        val intent = wakeIntent(this)
        if (at == null) {
            alarms.cancel(intent)
            return
        }
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        } catch (e: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    private fun cancelWake() {
        getSystemService<AlarmManager>()?.cancel(wakeIntent(this))
    }

    private fun chime() {
        try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 60).apply {
                startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
                scope.launch {
                    kotlinx.coroutines.delay(600)
                    release()
                }
            }
        } catch (_: RuntimeException) {
            // No tone generator on this device: the notification still shows.
        }
    }

    private fun goForeground(run: FocusRun?): Boolean = try {
        ServiceCompat.startForeground(
            this,
            ONGOING_ID,
            ongoing(run),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "Could not run the focus timer in the foreground", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Could not run the focus timer in the foreground", e)
        false
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW_FOCUS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ongoing(run: FocusRun?): Notification {
        val builder = NotificationCompat.Builder(this, TIMER_CHANNEL)
            .setSmallIcon(R.drawable.ic_hourglass)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setContentIntent(openApp())
        if (run == null) return builder.setContentTitle(getString(R.string.focus_title)).build()
        val title = when (run.phase) {
            FocusPhase.WORK -> if (run.isPaused) getString(R.string.focus_paused) else getString(R.string.focus_working, run.block)
            FocusPhase.REVIEW -> getString(R.string.focus_alert_work_done)
            FocusPhase.BREAK -> getString(R.string.focus_on_break)
            FocusPhase.READY -> getString(R.string.focus_alert_break_done)
        }
        builder.setContentTitle(title).setContentText(run.task.ifEmpty { getString(R.string.focus_title) })
        if (!run.isPaused && (run.phase == FocusPhase.WORK || run.phase == FocusPhase.BREAK)) {
            builder.setUsesChronometer(true).setChronometerCountDown(true).setWhen(run.phaseEndsAt).setShowWhen(true)
        }
        return builder.build()
    }

    private fun alert(title: String, text: String) {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_hourglass)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openApp())
            .build()
        try {
            manager.notify(ALERT_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission missing", e)
        }
    }

    /** "Where was your attention just now?", answered from the notification or in the app. */
    private fun probe() {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        fun action(answer: ProbeAnswer, label: Int) = NotificationCompat.Action(
            0,
            getString(label),
            PendingIntent.getForegroundService(
                this,
                answer.ordinal + 10,
                Intent(this, FocusService::class.java).putExtra(EXTRA_PROBE, answer.name),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_hourglass)
            .setContentTitle(getString(R.string.focus_probe_title))
            .setContentText(getString(R.string.focus_probe_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(PROBE_TIMEOUT_MS)
            .setContentIntent(openApp())
            .addAction(action(ProbeAnswer.ON_TASK, R.string.probe_on_task))
            .addAction(action(ProbeAnswer.ZONED_OUT, R.string.probe_zoned_out))
            .addAction(action(ProbeAnswer.PHONE, R.string.probe_phone))
            .build()
        try {
            manager.notify(PROBE_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission missing", e)
        }
        // A soft tone, so the probe is noticed with the phone face down.
        try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 40).apply {
                startTone(ToneGenerator.TONE_PROP_ACK, 200)
                scope.launch {
                    kotlinx.coroutines.delay(400)
                    release()
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    companion object {
        private const val TAG = "FocusService"
        private const val TIMER_CHANNEL = "focus_timer"
        private const val ALERT_CHANNEL = "focus_alerts"
        private const val ONGOING_ID = 4_101
        private const val ALERT_ID = 4_102
        private const val PROBE_ID = 4_103
        private const val PROBE_TIMEOUT_MS = 90_000L
        private const val EXTRA_PROBE = "probe"

        /** Starts the service (or tells it the session changed). */
        fun poke(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, FocusService::class.java))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Could not start the focus timer", e)
            }
        }

        private fun wakeIntent(context: Context): PendingIntent = PendingIntent.getForegroundService(
            context,
            1,
            Intent(context, FocusService::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun createChannels(context: Context) {
            val manager = context.getSystemService<NotificationManager>() ?: return
            manager.createNotificationChannel(
                NotificationChannel(TIMER_CHANNEL, context.getString(R.string.focus_channel_timer), NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL, context.getString(R.string.focus_channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                    setBypassDnd(true)
                },
            )
        }

        /** Clears a probe notification that was answered in the app. */
        fun cancelProbe(context: Context) = NotificationManagerCompat.from(context).cancel(PROBE_ID)
    }
}
