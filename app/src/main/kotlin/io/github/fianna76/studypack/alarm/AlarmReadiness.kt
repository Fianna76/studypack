package io.github.fianna76.studypack.alarm

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService

/** What Android must allow for alarms to ring and take over the screen, as checked right now. */
data class AlarmReadiness(
    /** Notifications are allowed (Android 13+ asks): the ringing alarm is a notification. */
    val notifications: Boolean = true,
    /** Full-screen notifications are allowed (Android 14+): they open the questions over the lock screen. */
    val fullScreen: Boolean = true,
    /** Exact alarms are allowed (Android 12): needed to ring on time. */
    val exactAlarms: Boolean = true,
    /** Notification access, for guarding other apps' alarms. */
    val notificationAccess: Boolean = false,
    /** Battery optimisation is off for StudyPack, so it is never kept from waking up. */
    val batteryUnrestricted: Boolean = true,
    /** "Display over other apps": a ringing alarm can open its questions while another screen is showing. */
    val overlay: Boolean = true,
    /** The Instagram Reels lock's accessibility service is switched on in Settings > Accessibility. */
    val reelsWatcher: Boolean = false,
) {
    /** Everything a quiz alarm needs to ring. */
    val canRing: Boolean get() = notifications && fullScreen && exactAlarms

    companion object {
        fun check(context: Context): AlarmReadiness {
            val alarms = context.getSystemService<AlarmManager>()
            val notifications = context.getSystemService<NotificationManager>()
            val power = context.getSystemService<PowerManager>()
            return AlarmReadiness(
                notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                fullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications?.canUseFullScreenIntent() != false,
                exactAlarms = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms?.canScheduleExactAlarms() != false,
                notificationAccess = ClockAlarmListener.isEnabled(context),
                batteryUnrestricted = power?.isIgnoringBatteryOptimizations(context.packageName) != false,
                overlay = Settings.canDrawOverlays(context),
                reelsWatcher = io.github.fianna76.studypack.reels.ReelsWatcher.isEnabled(context),
            )
        }

        /** Whether Android 13+ still needs to ask for the notification permission (rather than send to Settings). */
        fun needsNotificationPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    }
}

/** Settings pages where the user can allow what [AlarmReadiness] found missing. */
object AlarmSettingsIntents {

    private fun packageUri(context: Context) = Uri.fromParts("package", context.packageName, null)

    fun notifications(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    fun fullScreen(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri(context))
        } else {
            appInfo(context)
        }

    fun exactAlarms(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri(context))
        } else {
            appInfo(context)
        }

    fun notificationAccess(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ClockAlarmListener.component(context).flattenToString())
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }

    /** Settings > Accessibility, where the Reels lock is switched on. */
    fun accessibility(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun overlay(context: Context): Intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri(context))

    /** The list of apps and their battery optimisation (no special permission needed to open it). */
    fun battery(): Intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    /** App info: where "Allow restricted settings" is, for sideloaded apps on Android 13+. */
    fun appInfo(context: Context): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context))
}

/** The next alarm on the phone, whichever app set it ([AlarmManager.getNextAlarmClock]). */
data class NextPhoneAlarm(val triggerAt: Long, val packageName: String?, val appName: String?) {
    companion object {
        fun read(context: Context): NextPhoneAlarm? {
            val info = context.getSystemService<AlarmManager>()?.nextAlarmClock ?: return null
            val pkg = info.showIntent?.creatorPackage
            val name = pkg?.let {
                try {
                    val pm = context.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString()
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
            return NextPhoneAlarm(info.triggerTime, pkg, name)
        }
    }
}
