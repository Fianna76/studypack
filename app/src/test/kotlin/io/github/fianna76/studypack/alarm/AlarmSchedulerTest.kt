package io.github.fianna76.studypack.alarm

import android.app.AlarmManager
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import androidx.core.app.NotificationCompat
import android.service.notification.StatusBarNotification
import android.os.Process
import android.content.Intent
import android.app.PendingIntent
import android.app.Notification
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class AlarmSchedulerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val zone = ZoneId.of("Europe/Dublin")

    // Monday 7 December 2026, 22:00.
    private val now = ZonedDateTime.of(2026, 12, 7, 22, 0, 0, 0, zone).toInstant().toEpochMilli()

    private val store by lazy { AlarmStore(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "alarms.preferences_pb") }) }
    /** The phone's next alarm as Android would report it. */
    private var nextPhoneAlarm: NextPhoneAlarm? = null

    /** Rings started directly, and whether Android allows that (it doesn't from the background). */
    private val rungDirectly = mutableListOf<Pair<AlarmSource, String>>()
    private var directAllowed = false

    private val scheduler by lazy {
        AlarmScheduler(
            context,
            store,
            clock = { now },
            zone = { zone },
            nextPhoneAlarm = { nextPhoneAlarm },
            ringDirectly = { source, label -> directAllowed.also { if (it) rungDirectly += source to label } },
        )
    }
    private val alarmManager by lazy { context.getSystemService(AlarmManager::class.java) }

    @Before
    fun allowExactAlarms() {
        // Robolectric denies "Alarms & reminders" by default; on a phone USE_EXACT_ALARM grants it at install.
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() = scope.cancel()

    /** Alarms set by the scheduler (WorkManager may set its own). */
    private fun ours() = shadowOf(alarmManager).scheduledAlarms.filter {
        shadowOf(it.operation).savedIntent.component?.className == AlarmReceiver::class.java.name
    }

    @Test
    fun alarmsGoIntoTheSystemAlarmClock() = runBlocking {
        val alarm = store.save(QuizAlarm(0, 7, 15, days = AlarmTimes.WEEKDAYS))
        val next = scheduler.schedule(alarm)
        assertEquals(ZonedDateTime.of(2026, 12, 8, 7, 15, 0, 0, zone), next)

        // Shown as the phone's next alarm (status bar icon, lock screen), as the Clock app's are.
        val info = checkNotNull(alarmManager.nextAlarmClock)
        assertEquals(next!!.toInstant().toEpochMilli(), info.triggerTime)
        val scheduled = ours().single()
        val fire = shadowOf(scheduled.operation).savedIntent
        assertEquals(AlarmReceiver.ACTION_FIRE, fire.action)
        assertEquals(alarm.id, fire.getIntExtra(AlarmReceiver.EXTRA_ALARM_ID, 0))
    }

    @Test
    fun switchedOffAlarmsAreTakenOut() = runBlocking {
        val alarm = store.save(QuizAlarm(0, 7, 15))
        scheduler.schedule(alarm)
        assertEquals(1, ours().size)
        assertNull(scheduler.schedule(alarm.copy(enabled = false)))
        assertEquals(0, ours().size)
    }

    @Test
    fun rescheduleAllCoversEverySavedAlarm() = runBlocking {
        store.save(QuizAlarm(0, 7, 0))
        store.save(QuizAlarm(0, 8, 0))
        store.save(QuizAlarm(0, 9, 0, enabled = false))
        scheduler.rescheduleAll()
        assertEquals(2, ours().size)
    }

    @Test
    fun withoutExactAlarmsNothingIsScheduled() = runBlocking {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertNull(scheduler.schedule(store.save(QuizAlarm(0, 7, 15))))
        assertEquals(0, ours().size)
    }

    @Test
    fun ringNowStartsAtOnceWhenAndroidAllowsIt() {
        // "Try it now" with StudyPack on screen: no alarm, so no 5-second wait for one.
        directAllowed = true
        scheduler.ringNow(AlarmSource.Test(null), "Test alarm")
        assertEquals(listOf(AlarmSource.Test(null) to "Test alarm"), rungDirectly)
        assertEquals(0, ours().size)
    }

    @Test
    fun ringNowGoesThroughAnExactAlarmFromTheBackground() {
        scheduler.ringNow(AlarmSource.System("com.google.android.deskclock", "Clock", "key"), "Wake up")
        val scheduled = ours().single()
        val intent = shadowOf(scheduled.operation).savedIntent
        assertEquals(AlarmReceiver.ACTION_RING_NOW, intent.action)
        assertEquals(AlarmSource.System("com.google.android.deskclock", "Clock", "key"), AlarmReceiver.decode(intent.getStringExtra(AlarmReceiver.EXTRA_SOURCE)))
        assertEquals("Wake up", intent.getStringExtra(AlarmReceiver.EXTRA_LABEL))
        assertEquals(now + 200, scheduled.triggerAtTime)
    }

    private fun guardAlarm() = ours().singleOrNull { shadowOf(it.operation).savedIntent.action == AlarmReceiver.ACTION_GUARD }

    @Test
    fun theGuardRingsJustAfterTheClockAppsNextAlarm() = runBlocking {
        val clockAlarm = now + 9 * 60 * 60 * 1000L
        nextPhoneAlarm = NextPhoneAlarm(clockAlarm, "com.google.android.deskclock", "Clock")
        store.saveGuard(GuardSettings(enabled = true))
        scheduler.rescheduleAll()

        val guard = checkNotNull(guardAlarm())
        assertEquals(clockAlarm + GuardTiming.GRACE_MS, guard.triggerAtTime)
        val intent = shadowOf(guard.operation).savedIntent
        assertEquals("com.google.android.deskclock", intent.getStringExtra(AlarmReceiver.EXTRA_PACKAGE))
        assertEquals("Clock", intent.getStringExtra(AlarmReceiver.EXTRA_LABEL))
        // Not an alarm clock: that would hide the Clock app's alarm as the phone's next one.
        assertNull(alarmManager.nextAlarmClock)

        // The Clock alarm moved (snoozed, say): so does the guard.
        nextPhoneAlarm = NextPhoneAlarm(clockAlarm + 600_000, "com.google.android.deskclock", "Clock")
        scheduler.scheduleGuard(store.currentGuard())
        assertEquals(clockAlarm + 600_000 + GuardTiming.GRACE_MS, guardAlarm()?.triggerAtTime)
    }

    @Test
    fun noGuardAlarmWhenGuardingIsOffOrNothingElseIsDue() = runBlocking {
        nextPhoneAlarm = NextPhoneAlarm(now + 60_000, "com.google.android.deskclock", "Clock")
        store.saveGuard(GuardSettings(enabled = true))
        scheduler.rescheduleAll()
        assertEquals(1, ours().size)

        assertNull(scheduler.scheduleGuard(GuardSettings(enabled = false)))
        assertNull(guardAlarm())

        nextPhoneAlarm = NextPhoneAlarm(now + 60_000, context.packageName, "StudyPack")
        assertNull("StudyPack's own alarm", scheduler.scheduleGuard(GuardSettings(enabled = true)))
        nextPhoneAlarm = null
        assertNull(scheduler.scheduleGuard(GuardSettings(enabled = true)))
        assertNull(guardAlarm())
    }

    private fun clockNotification(channel: String, title: String, text: String): StatusBarNotification {
        val open = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, channel)
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(open, true)
            .setContentTitle(title)
            .setContentText(text)
            .build()
        @Suppress("DEPRECATION")
        return StatusBarNotification("com.google.android.deskclock", "com.google.android.deskclock", 1, null, 0, 0, 0, notification, Process.myUserHandle(), now)
    }

    @Test
    fun aClockAlarmOnAChannelSharedWithTimersIsStillAnAlarm() {
        // Google's Clock app rings alarms and timers on one channel ("Firing alarms & timers").
        assertTrue(ClockAlarmDetector.isRingingAlarm(clockNotification("firing_alarms_and_timers", "Alarm", "7:00 AM"), context.packageName))
        assertFalse(ClockAlarmDetector.isRingingAlarm(clockNotification("firing_alarms_and_timers", "Timer", "Time's up"), context.packageName))
    }
}
