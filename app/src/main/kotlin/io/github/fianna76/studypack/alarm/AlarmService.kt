package io.github.fianna76.studypack.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Rings an alarm (sound at alarm volume, vibration, a full-screen notification over the lock screen) until its
 * questions are answered. Nothing in the notification turns it off: only [ChallengeProgress.isComplete] does, when the
 * challenge screen clears the ringing alarm from [AlarmStore]. The service is not exported, so no other app (or
 * voice assistant) can stop it either.
 */
class AlarmService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as StudyPackApplication).container

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching: Job? = null
    private var hushJob: Job? = null
    private var volumeJob: Job? = null
    private var hushed = false
    /** Another app's guarded alarm is playing its own sound, so StudyPack's is held back ([GuardedAlarms]). */
    private var deferred = false
    private var deferJob: Job? = null
    private var lastStartId = 0
    private var frontJob: Job? = null
    private var ringingSince = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // A foreground service must say so promptly, before anything slow.
        if (!goForeground(current.value)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val ringingHere = current.value != null
        when (intent?.action) {
            ACTION_HUSH -> if (ringingHere) hush() else scope.launch { resume() }
            ACTION_REPOST -> if (ringingHere) Unit else scope.launch { resume() }
            ACTION_FIRE -> scope.launch { fire(intent.getIntExtra(EXTRA_ALARM_ID, 0)) }
            ACTION_RING -> scope.launch {
                val source = AlarmReceiver.decode(intent.getStringExtra(EXTRA_SOURCE))
                if (source == null) resume() else ring(source, intent.getStringExtra(EXTRA_LABEL).orEmpty())
            }
            // Restarted by Android after being stopped (START_STICKY), or asked to carry on.
            else -> scope.launch { resume() }
        }
        return START_STICKY
    }

    /** A quiz alarm's time has come: ring with its rules, and put its next time in the schedule. */
    private suspend fun fire(alarmId: Int) {
        val alarm = container.alarmStore.alarm(alarmId)
        if (alarm == null || !alarm.enabled) {
            resume()
            return
        }
        if (alarm.repeats) {
            container.alarmScheduler.schedule(alarm)
        } else {
            container.alarmStore.setEnabled(alarm.id, false)
        }
        start(ActiveAlarm(AlarmSource.Quiz(alarm.id), alarm.label, alarm.rules, System.currentTimeMillis(), Random.nextLong(), sound = alarm.sound))
    }

    private suspend fun ring(source: AlarmSource, label: String) {
        val store = container.alarmStore
        val alarm = when (source) {
            is AlarmSource.Quiz -> store.alarm(source.alarmId)
            is AlarmSource.Test -> source.alarmId?.let { store.alarm(it) }
            is AlarmSource.System -> null
        }
        val guard = store.currentGuard()
        val rules = alarm?.rules ?: guard.rules
        val sound = if (alarm != null) alarm.sound else guard.sound
        start(ActiveAlarm(source, label, rules, System.currentTimeMillis(), Random.nextLong(), sound = sound))
    }

    /** Carries on ringing the alarm saved in [AlarmStore], if any (after a restart or a reboot). */
    private suspend fun resume() {
        val active = container.alarmStore.currentActive()
        if (active == null || active.isComplete) {
            if (active != null) container.alarmStore.clearActive()
            if (current.value == null) shutDown()
            return
        }
        start(active)
    }

    private suspend fun start(candidate: ActiveAlarm) {
        val alreadyRinging = current.value != null
        val ringing = container.alarmStore.startRinging(candidate)
        if (!alreadyRinging) GuardLog.add(this, "StudyPack ringing (${candidate.source::class.simpleName})")
        current.value = ringing
        notify(ringing)
        if (!alreadyRinging) {
            ringingSince = System.currentTimeMillis()
            openQuestions()
        }
        if (frontJob == null) frontJob = scope.launch { keepQuestionsInFront() }
        // Decided before any sound starts, so a guarded alarm's own sound is never talked over, even briefly.
        deferred = !GuardedAlarms.shouldPlayOwnSound(container.alarmStore.currentGuard(), GuardedAlarms.ringing.value)
        startSound(ringing.sound)
        if (watching == null) {
            // Stop exactly when the challenge screen clears the ringing alarm.
            watching = scope.launch {
                container.alarmStore.active.collect { active ->
                    if (active == null || active.isComplete) {
                        shutDown()
                    } else {
                        current.value = active
                        notify(active)
                    }
                }
            }
        }
    }

    /**
     * Opens the questions. The full-screen notification does that only while the phone is locked or asleep; when the
     * screen is on (the Clock app's alarm turned it on, say) Android shows a banner instead. Opening the screen from
     * the background needs "Display over other apps"; without it Android ignores this and the banner remains.
     */
    private fun openQuestions() {
        try {
            startActivity(AlarmActivity.intent(this))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open the questions", e)
        }
    }

    /**
     * Another app's alarm screen (the Clock app's, which a guarded alarm opens just as StudyPack starts ringing) can
     * land on top of the questions, most of all when the screen was off and both open at once. So while the questions
     * aren't in front, they're brought back: during the first minute of ringing, and for as long as a guarded alarm
     * is still ringing. After that, leaving the questions is allowed (the notification brings them back).
     */
    private suspend fun keepQuestionsInFront() {
        while (scope.isActive && current.value != null) {
            delay(FRONT_CHECK_MS)
            if (current.value == null) break
            val early = System.currentTimeMillis() - ringingSince < FRONT_WINDOW_MS
            val guardedRinging = GuardedAlarms.ringing.value.isNotEmpty()
            if (AlarmActivity.inFront.value || !(early || guardedRinging)) continue
            // Give a just-opened screen a moment to come up before trying again.
            delay(FRONT_SETTLE_MS)
            if (current.value == null || AlarmActivity.inFront.value) continue
            if (Settings.canDrawOverlays(this)) {
                openQuestions()
            } else {
                // Without "Display over other apps" a background start is ignored: a fresh full-screen notification
                // is the other way Android lets the questions open over the lock screen or another alarm.
                repostFullScreen()
            }
        }
        frontJob = null
    }

    private fun repostFullScreen() {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        manager.cancel(FRONT_NOTIFICATION_ID)
        try {
            manager.notify(FRONT_NOTIFICATION_ID, notification(current.value, ongoing = false))
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission missing", e)
        }
    }

    private fun goForeground(active: ActiveAlarm?): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(active),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException (Android 12+) is an IllegalStateException.
        Log.w(TAG, "Could not start ringing in the foreground", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Could not start ringing in the foreground", e)
        false
    }

    private fun notify(active: ActiveAlarm) {
        val manager = NotificationManagerCompat.from(this)
        if (manager.areNotificationsEnabled()) {
            try {
                manager.notify(NOTIFICATION_ID, notification(active))
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification permission missing", e)
            }
        }
    }

    private fun notification(active: ActiveAlarm?, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            AlarmActivity.intent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Swiping the notification away (allowed from Android 14) brings it straight back.
        val repost = PendingIntent.getService(
            this,
            1,
            Intent(this, AlarmService::class.java).setAction(ACTION_REPOST),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = active?.label?.takeIf { it.isNotBlank() } ?: getString(R.string.alarm_ringing_title)
        val text = active?.let {
            val left = (it.rules.requiredCorrect - it.progress.correct).coerceAtLeast(0)
            resources.getQuantityString(R.plurals.alarm_ringing_text, left, left)
        } ?: getString(R.string.alarm_ringing_starting)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            // Not setSilent(): NotificationCompat puts silent notifications in a group whose alerts are suppressed,
            // and Android then never fires the full-screen intent, so the questions didn't open over the lock screen.
            // The channel itself has no sound or vibration; the service plays both.
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(R.drawable.ic_quiz, getString(R.string.alarm_answer_questions), open)
        if (!ongoing) {
            // The extra nudge ([repostFullScreen]): goes away by itself, the ongoing notification stays.
            return builder.setOngoing(false).setTimeoutAfter(FRONT_CHECK_MS * 4).build()
        }
        return builder
            .setDeleteIntent(repost)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
            .apply { flags = flags or Notification.FLAG_NO_CLEAR }
    }

    // Sound, vibration and volume

    private fun startSound(sound: AlarmSound?) {
        if (wakeLock == null) {
            wakeLock = getSystemService<PowerManager>()?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StudyPack:alarm")?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_MS)
            }
        }
        if (player == null) player = createPlayer(sound)
        if (vibrator == null) vibrator = vibratorService()
        updateSound()
        if (volumeJob == null) volumeJob = scope.launch { holdVolume() }
        if (deferJob == null) {
            // The guarded alarm stopping (turned off, snoozed, timed out) brings in StudyPack's own sound.
            deferJob = scope.launch {
                combine(GuardedAlarms.ringing, container.alarmStore.guard) { others, guard -> !GuardedAlarms.shouldPlayOwnSound(guard, others) }
                    .distinctUntilChanged()
                    .collect {
                        deferred = it
                        updateSound()
                    }
            }
        }
    }

    /** Plays unless held back by a guarded alarm's own sound or by answering questions ([hush]). */
    private fun updateSound() {
        if (hushed || deferred) pause() else play()
    }

    /** A player for [sound], falling back to the phone's alarm sound (and then others) if it can't be played. */
    private fun createPlayer(sound: AlarmSound?): MediaPlayer? {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val candidates = listOfNotNull(
            sound?.uri?.toUri(),
            RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM),
            Settings.System.DEFAULT_ALARM_ALERT_URI,
            RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
        )
        for (uri: Uri in candidates) {
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(attributes)
                player.setDataSource(this, uri)
                player.isLooping = true
                player.prepare()
                return player
            } catch (e: Exception) {
                // Any failure (a deleted ringtone, a cloud URI) moves on to the next sound.
                Log.w(TAG, "Alarm sound $uri failed", e)
                player.release()
            }
        }
        return null
    }

    private fun play() {
        player?.let { if (!it.isPlaying) it.start() }
        vibrator?.let { vibrate(it) }
    }

    private fun pause() {
        player?.let { if (it.isPlaying) it.pause() }
        vibrator?.cancel()
    }

    private fun vibratorService(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService<VibratorManager>()?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService<Vibrator>()
        }?.takeIf { it.hasVibrator() }

    private fun vibrate(vibrator: Vibrator) {
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }

    /** Turning the alarm volume down to nothing would be a way out, so it is kept at a usable level while ringing. */
    private suspend fun holdVolume() {
        val audio = getSystemService<AudioManager>() ?: return
        while (scope.isActive) {
            try {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val floor = (max * MIN_VOLUME_FRACTION).toInt().coerceAtLeast(1)
                // Not while another app's alarm plays its own sound: that one rings at the volume the user chose.
                if (!deferred && audio.getStreamVolume(AudioManager.STREAM_ALARM) < floor) {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, floor, 0)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Could not raise the alarm volume", e)
                return
            }
            delay(VOLUME_CHECK_MS)
        }
    }

    /** Quiet while the questions are being answered; the alarm comes back if they stop. */
    private fun hush() {
        if (current.value == null) return
        hushed = true
        pause()
        hushJob?.cancel()
        hushJob = scope.launch {
            delay(HUSH_MS)
            hushed = false
            if (current.value != null) updateSound()
        }
    }

    private fun shutDown() {
        watching?.cancel()
        watching = null
        frontJob?.cancel()
        frontJob = null
        NotificationManagerCompat.from(this).cancel(FRONT_NOTIFICATION_ID)
        hushJob?.cancel()
        deferJob?.cancel()
        deferJob = null
        volumeJob?.cancel()
        volumeJob = null
        player?.run {
            runCatching { stop() }
            release()
        }
        player = null
        vibrator?.cancel()
        vibrator = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        current.value = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // Only if nothing was asked of the service since (an alarm going off just as another is turned off).
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        if (current.value != null) shutDown()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlarmService"
        const val CHANNEL_ID = "quiz_alarms"
        private const val NOTIFICATION_ID = 4711
        private const val FRONT_NOTIFICATION_ID = 4712
        private const val FRONT_CHECK_MS = 2_000L
        private const val FRONT_SETTLE_MS = 1_000L
        private const val FRONT_WINDOW_MS = 60_000L
        private const val ACTION_FIRE = "io.github.fianna76.studypack.alarm.SERVICE_FIRE"
        private const val ACTION_RING = "io.github.fianna76.studypack.alarm.SERVICE_RING"
        private const val ACTION_HUSH = "io.github.fianna76.studypack.alarm.SERVICE_HUSH"
        private const val ACTION_REPOST = "io.github.fianna76.studypack.alarm.SERVICE_REPOST"
        private const val EXTRA_ALARM_ID = "alarm_id"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_LABEL = "label"

        /** How long a tap on the challenge screen keeps the alarm quiet. */
        const val HUSH_MS = 30_000L
        private const val VOLUME_CHECK_MS = 1_500L
        private const val MIN_VOLUME_FRACTION = 0.6f
        private const val WAKE_LOCK_MS = 3 * 60 * 60 * 1000L

        private val current = MutableStateFlow<ActiveAlarm?>(null)

        /** The alarm ringing in this process right now, or `null`. */
        val ringing: StateFlow<ActiveAlarm?> = current.asStateFlow()

        fun fire(context: Context, alarmId: Int): Boolean =
            start(context, Intent(context, AlarmService::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ALARM_ID, alarmId))

        /** Starts ringing; false when Android doesn't allow starting it from where the app is now. */
        fun ring(context: Context, source: AlarmSource, label: String): Boolean = start(
            context,
            Intent(context, AlarmService::class.java)
                .setAction(ACTION_RING)
                .putExtra(EXTRA_SOURCE, AlarmReceiver.encode(source))
                .putExtra(EXTRA_LABEL, label),
        )

        /** Quietens the alarm for [HUSH_MS] (called while questions are being answered). */
        fun hush(context: Context) {
            if (current.value != null) start(context, Intent(context, AlarmService::class.java).setAction(ACTION_HUSH))
        }

        private fun start(context: Context, intent: Intent): Boolean = try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: in the background without an exemption.
            Log.w(TAG, "Could not start the alarm", e)
            false
        }

        fun createChannel(context: Context) {
            val manager = context.getSystemService<NotificationManager>() ?: return
            val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.alarm_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.alarm_channel_description)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
