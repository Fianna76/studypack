package io.github.fianna76.studypack.alarm

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import io.github.fianna76.studypack.StudyPackApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * The hook into the phone's own alarms. Android has no API to intercept another app's alarm, but every alarm app
 * shows a full-screen "alarm" notification while it rings, and a notification listener (which the user switches on
 * in Settings) sees it. When the Clock app's alarm (or any other app's) goes off:
 *
 * 1. StudyPack starts ringing with the guard's rules ([AlarmScheduler.ringNow]);
 * 2. once it is, the other app's alarm is turned off with its own Dismiss button, so only StudyPack sounds
 *    ([GuardSettings.silenceOtherApp]);
 * 3. turning the other alarm off in its own app does not help: StudyPack keeps ringing until the questions are done,
 *    and then dismisses the other alarm if it is still there.
 *
 * Only notifications that [ClockAlarmDetector] recognises as a ringing alarm are looked at; nothing is stored or sent.
 */
class ClockAlarmListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as StudyPackApplication).container

    /** Keys of other apps' ringing alarms that StudyPack has taken over. */
    private val guarded = LinkedHashSet<String>()

    override fun onCreate() {
        super.onCreate()
        // When StudyPack's alarm stops (the questions are done), turn off any guarded alarm still showing.
        scope.launch {
            AlarmService.ringing.map { it != null }.distinctUntilChanged().drop(1).collect { ringing ->
                if (!ringing) {
                    guarded.toList().forEach { dismiss(it) }
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        // An alarm may already be ringing (the listener was just switched on, or restarted).
        runCatching { activeNotifications }.getOrNull()?.forEach { onNotificationPosted(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!ClockAlarmDetector.isRingingAlarm(sbn, packageName)) return
        if (sbn.key in guarded) return
        scope.launch {
            val guard = container.alarmStore.currentGuard()
            if (!guard.enabled || !guarded.add(sbn.key)) return@launch
            val appName = appLabel(sbn.packageName)
            val title = sbn.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            container.alarmScheduler.ringNow(AlarmSource.System(sbn.packageName, appName, sbn.key), title.ifBlank { appName })
            if (guard.silenceOtherApp) {
                // Silence the other alarm only once StudyPack is ringing, so there is never a moment of no alarm.
                val started = withTimeoutOrNull(START_TIMEOUT_MS) { AlarmService.ringing.first { it != null } }
                if (started != null) dismiss(sbn.key)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        guarded.remove(sbn.key)
    }

    /** Presses the other alarm's own Dismiss (or Stop) button. */
    private fun dismiss(key: String) {
        val sbn = runCatching { getActiveNotifications(arrayOf(key)) }.getOrNull()?.firstOrNull() ?: return
        val actions = sbn.notification.actions.orEmpty()
        val index = ClockAlarmDetector.dismissActionIndex(actions.map { it.title?.toString().orEmpty() }) ?: return
        try {
            actions[index].actionIntent?.send()
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "The alarm's dismiss button no longer works", e)
        }
    }

    private fun appLabel(packageName: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ClockAlarmListener"
        private const val START_TIMEOUT_MS = 15_000L

        /** Whether the user has given StudyPack notification access (Settings → Notifications → Device & app notifications). */
        fun isEnabled(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        fun component(context: Context) = ComponentName(context, ClockAlarmListener::class.java)
    }
}

/** Recognising another app's ringing alarm from its notification. Kept free of Android types for tests. */
object ClockAlarmDetector {

    fun isRingingAlarm(sbn: StatusBarNotification, ownPackage: String): Boolean {
        val n = sbn.notification ?: return false
        return isRingingAlarm(
            packageName = sbn.packageName,
            ownPackage = ownPackage,
            category = n.category,
            hasFullScreenIntent = n.fullScreenIntent != null,
            texts = listOfNotNull(
                n.channelId,
                n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            ),
        )
    }

    /**
     * A ringing alarm is an "alarm" notification with a full-screen intent (the screen that takes over the phone);
     * "upcoming alarm" and "missed alarm" notifications have none. Timers ring the same way, so anything that calls
     * itself a timer or stopwatch is left alone.
     */
    fun isRingingAlarm(packageName: String, ownPackage: String, category: String?, hasFullScreenIntent: Boolean, texts: List<String>): Boolean {
        if (packageName == ownPackage || packageName.startsWith("$ownPackage.")) return false
        if (category != Notification.CATEGORY_ALARM || !hasFullScreenIntent) return false
        val lower = texts.joinToString(" ").lowercase(Locale.ROOT)
        return NOT_ALARMS.none { it in lower }
    }

    /**
     * Which of an alarm notification's buttons turns it off: one called Dismiss, Stop, Turn off and so on; failing
     * that, with two buttons of which one is Snooze, the other one. `null` if none can be told apart.
     */
    fun dismissActionIndex(titles: List<String>): Int? {
        val lower = titles.map { it.lowercase(Locale.ROOT).trim() }
        lower.indexOfFirst { title -> SNOOZE.none { it in title } && DISMISS.any { it in title } }.takeIf { it >= 0 }?.let { return it }
        if (lower.size == 2) {
            val snooze = lower.indexOfFirst { title -> SNOOZE.any { it in title } }
            if (snooze >= 0) return 1 - snooze
        }
        return null
    }

    private val NOT_ALARMS = listOf("timer", "stopwatch", "countdown")
    private val SNOOZE = listOf("snooze", "schlummer", "répéter", "posponer", "rinvia", "sluimer")
    private val DISMISS = listOf(
        "dismiss", "stop", "turn off", "cancel", "off", "done",
        "beenden", "ausschalten", "arrêter", "désactiver", "detener", "descartar", "interrompi", "chiudi", "uitzetten",
    )
}
