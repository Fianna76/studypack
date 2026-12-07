package io.github.fianna76.studypack.alarm

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import android.text.format.DateFormat
import android.widget.Toast
import io.github.fianna76.studypack.MainActivity
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Android's standard alarm intents, so StudyPack can be picked as the app that sets alarms: "set an alarm for 7"
 * from a voice assistant, the alarm shortcut of another app, or "show alarms". An alarm set this way is a quiz alarm
 * with the rules last used. There is deliberately no handler for "dismiss alarm": nothing outside the questions
 * turns a quiz alarm off.
 */
class SetAlarmActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = intent
        when (intent?.action) {
            AlarmClock.ACTION_SET_ALARM -> setAlarm(intent)
            else -> open(MainActivity.ACTION_SHOW_QUIZ_ALARMS)
        }
        finish()
    }

    private fun setAlarm(intent: Intent) {
        if (!intent.hasExtra(AlarmClock.EXTRA_HOUR)) {
            open(MainActivity.ACTION_NEW_QUIZ_ALARM)
            return
        }
        val request = AlarmRequest.from(
            hour = intent.getIntExtra(AlarmClock.EXTRA_HOUR, 0),
            minute = intent.getIntExtra(AlarmClock.EXTRA_MINUTES, 0),
            calendarDays = intent.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS),
            label = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE),
        )
        val container = (application as StudyPackApplication).container
        val skipUi = intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false)
        val appContext = applicationContext
        container.applicationScope.launch {
            val store = container.alarmStore
            val saved = store.save(request.toAlarm(store.defaultRules()))
            container.alarmScheduler.schedule(saved)
            withContext(Dispatchers.Main) {
                val time = DateFormat.getTimeFormat(appContext).format(
                    Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, saved.hour)
                        set(Calendar.MINUTE, saved.minute)
                    }.time,
                )
                Toast.makeText(appContext, appContext.getString(R.string.alarm_set_toast, time), Toast.LENGTH_LONG).show()
            }
        }
        if (!skipUi) open(MainActivity.ACTION_SHOW_QUIZ_ALARMS)
    }

    private fun open(action: String) {
        startActivity(Intent(this, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** An alarm asked for through [AlarmClock.ACTION_SET_ALARM]. */
data class AlarmRequest(val hour: Int, val minute: Int, val days: Set<Int>, val label: String) {

    fun toAlarm(rules: ChallengeRules) = QuizAlarm(id = 0, hour = hour, minute = minute, days = days, label = label, rules = rules)

    companion object {
        /** [calendarDays] are [Calendar] day numbers (Sunday = 1); quiz alarms use ISO numbers (Monday = 1). */
        fun from(hour: Int, minute: Int, calendarDays: List<Int>?, label: String?) = AlarmRequest(
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            days = calendarDays.orEmpty().filter { it in Calendar.SUNDAY..Calendar.SATURDAY }
                .map { if (it == Calendar.SUNDAY) 7 else it - 1 }.toSet(),
            label = label.orEmpty().trim(),
        )
    }
}
