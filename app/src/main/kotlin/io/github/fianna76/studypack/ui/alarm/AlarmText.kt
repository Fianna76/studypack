package io.github.fianna76.studypack.ui.alarm

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.alarm.AlarmTimes
import io.github.fianna76.studypack.alarm.ChallengeRules
import io.github.fianna76.studypack.data.PackChoice
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale

/** [hour]:[minute] in the phone's 12- or 24-hour style. */
fun formatTime(context: Context, hour: Int, minute: Int): String =
    DateFormat.getTimeFormat(context).format(
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }.time,
    )

@Composable
fun timeText(hour: Int, minute: Int): String {
    LocalConfiguration.current // recompose when the locale changes
    return formatTime(LocalContext.current, hour, minute)
}

/** The days of the week in the locale's order (Monday first in most of Europe, Sunday first in the US). */
@Composable
fun localeWeek(): List<DayOfWeek> {
    val locale = locale()
    val first = DayOfWeek.of(((Calendar.getInstance(locale).firstDayOfWeek + 5) % 7) + 1)
    return AlarmTimes.weekFrom(first).map(DayOfWeek::of)
}

@Composable
fun dayName(day: DayOfWeek, style: TextStyle = TextStyle.SHORT): String = day.getDisplayName(style, locale())

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales.let { if (it.isEmpty) Locale.ROOT else it[0] }

/** "Once", "Every day", "Weekdays", "Weekends" or the days themselves ("Mon, Wed, Fri"). */
@Composable
fun daysText(days: Set<Int>): String = when (days) {
    emptySet<Int>() -> stringResource(R.string.alarm_days_once)
    AlarmTimes.EVERY_DAY -> stringResource(R.string.alarm_days_every_day)
    AlarmTimes.WEEKDAYS -> stringResource(R.string.alarm_days_weekdays)
    AlarmTimes.WEEKEND -> stringResource(R.string.alarm_days_weekends)
    else -> localeWeek().filter { it.value in days }.map { dayName(it) }.joinToString(", ")
}

/** "3 right answers from all packs · or 5 wrong". */
@Composable
fun rulesText(rules: ChallengeRules, packs: List<PackChoice>): String {
    val chosen = packs.filter { it.id in rules.packIds }
    val source = when {
        chosen.isEmpty() -> stringResource(R.string.alarm_rules_all_packs)
        chosen.size == 1 -> stringResource(R.string.alarm_rules_one_pack, chosen.single().title)
        else -> pluralStringResource(R.plurals.alarm_rules_packs, chosen.size, chosen.size)
    }
    val right = pluralStringResource(R.plurals.alarm_rules_right, rules.requiredCorrect, rules.requiredCorrect, source)
    if (rules.maxWrong <= 0) return right
    return right + stringResource(R.string.module_summary_separator) + pluralStringResource(R.plurals.alarm_rules_wrong, rules.maxWrong, rules.maxWrong)
}

/** "10 min free each day, then 3 right answers from all packs for every 10 min more". */
@Composable
fun reelsText(reels: io.github.fianna76.studypack.reels.ReelsSettings, packs: List<PackChoice>): String =
    pluralStringResource(R.plurals.reels_rules_grace, reels.graceMinutes, reels.graceMinutes) +
        stringResource(R.string.module_summary_separator) +
        pluralStringResource(R.plurals.reels_rules_interval, reels.intervalMinutes, reels.intervalMinutes, rulesText(reels.rules, packs))

/** "in 7 h 12 min" until [triggerAt]. */
@Composable
fun untilText(triggerAt: Long, now: Long): String {
    val minutes = ((triggerAt - now + 59_999) / 60_000).coerceAtLeast(0)
    val hours = minutes / 60
    val rest = (minutes % 60).toInt()
    return when {
        hours >= 24 -> pluralStringResource(R.plurals.alarm_in_days, (hours / 24).toInt(), (hours / 24).toInt())
        hours > 0 -> stringResource(R.string.alarm_in_hours, hours.toInt(), rest)
        else -> pluralStringResource(R.plurals.alarm_in_minutes, rest, rest)
    }
}

/** A clock time for "Next alarm on this phone": the day too, when it is not today. */
@Composable
fun dateTimeText(epochMillis: Long): String {
    LocalConfiguration.current // recompose when the locale changes
    val flags = DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
    return DateUtils.formatDateTime(LocalContext.current, epochMillis, flags)
}
