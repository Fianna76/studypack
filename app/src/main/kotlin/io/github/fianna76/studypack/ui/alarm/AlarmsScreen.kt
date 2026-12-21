package io.github.fianna76.studypack.ui.alarm

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.alarm.AlarmActivity
import io.github.fianna76.studypack.alarm.AlarmReadiness
import io.github.fianna76.studypack.alarm.AlarmSettingsIntents
import io.github.fianna76.studypack.alarm.GuardLog
import io.github.fianna76.studypack.alarm.GuardSettings
import io.github.fianna76.studypack.alarm.NextPhoneAlarm
import io.github.fianna76.studypack.alarm.QuizAlarm
import io.github.fianna76.studypack.reels.ReelsBudget
import io.github.fianna76.studypack.reels.ReelsSettings
import io.github.fianna76.studypack.ui.components.BackButton
import io.github.fianna76.studypack.ui.components.SectionHeader
import io.github.fianna76.studypack.ui.navigation.AlarmEditRoute
import io.github.fianna76.studypack.ui.theme.tabular
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
fun AlarmsScreen(
    onBack: () -> Unit,
    onEdit: (AlarmEditRoute) -> Unit,
    viewModel: AlarmsViewModel = viewModel(factory = AlarmsViewModel.Factory),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var readiness by remember { mutableStateOf(AlarmReadiness.check(context)) }
    var nextPhoneAlarm by remember { mutableStateOf(NextPhoneAlarm.read(context)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Permissions are granted in Settings: check again whenever the screen comes back.
    LifecycleResumeEffect(Unit) {
        val before = readiness
        readiness = AlarmReadiness.check(context)
        nextPhoneAlarm = NextPhoneAlarm.read(context)
        now = System.currentTimeMillis()
        if (!before.exactAlarms && readiness.exactAlarms) viewModel.reschedule()
        onPauseOrDispose {}
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        readiness = AlarmReadiness.check(context)
    }
    val defaultLabel = stringResource(R.string.alarm_try_label)
    var guardLog by remember { mutableStateOf<String?>(null) }
    guardLog?.let { log ->
        GuardLogDialog(
            log = log,
            onClear = {
                GuardLog.clear(context)
                guardLog = ""
            },
            onDismiss = { guardLog = null },
        )
    }
    AlarmsContent(
        state = state,
        readiness = readiness,
        nextPhoneAlarm = nextPhoneAlarm,
        now = now,
        actions = AlarmsActions(
            onBack = onBack,
            onAdd = { onEdit(AlarmEditRoute()) },
            onEdit = { onEdit(AlarmEditRoute(it.id)) },
            onEditGuard = { onEdit(AlarmEditRoute(guard = true)) },
            onToggle = viewModel::setEnabled,
            onGuardChange = viewModel::setGuard,
            onTry = { alarm ->
                viewModel.tryNow(alarm, defaultLabel)
                context.startActivity(AlarmActivity.intent(context))
            },
            onOpenRinging = { context.startActivity(AlarmActivity.intent(context)) },
            onAllowNotifications = {
                if (AlarmReadiness.needsNotificationPermission(context)) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    context.open(AlarmSettingsIntents.notifications(context))
                }
            },
            onAllowFullScreen = { context.open(AlarmSettingsIntents.fullScreen(context)) },
            onAllowExactAlarms = { context.open(AlarmSettingsIntents.exactAlarms(context)) },
            onAllowNotificationAccess = { context.open(AlarmSettingsIntents.notificationAccess(context)) },
            onAllowOverlay = { context.open(AlarmSettingsIntents.overlay(context)) },
            onOpenAppInfo = { context.open(AlarmSettingsIntents.appInfo(context)) },
            onBattery = { context.open(AlarmSettingsIntents.battery()) },
            onGuardLog = { guardLog = GuardLog.read(context) },
            onReelsChange = viewModel::setReels,
            onEditReels = { onEdit(AlarmEditRoute(reels = true)) },
            onCancelReelsPending = viewModel::cancelReelsPending,
            onAllowReelsWatcher = { context.open(AlarmSettingsIntents.accessibility()) },
        ),
    )
}

private fun Context.open(intent: Intent) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        startActivity(AlarmSettingsIntents.appInfo(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

class AlarmsActions(
    val onBack: () -> Unit = {},
    val onAdd: () -> Unit = {},
    val onEdit: (QuizAlarm) -> Unit = {},
    val onEditGuard: () -> Unit = {},
    val onToggle: (QuizAlarm, Boolean) -> Unit = { _, _ -> },
    val onGuardChange: ((GuardSettings) -> GuardSettings) -> Unit = {},
    /** Rings now with an alarm's rules, or the guard's when `null`. */
    val onTry: (QuizAlarm?) -> Unit = {},
    val onOpenRinging: () -> Unit = {},
    val onAllowNotifications: () -> Unit = {},
    val onAllowFullScreen: () -> Unit = {},
    val onAllowExactAlarms: () -> Unit = {},
    val onAllowNotificationAccess: () -> Unit = {},
    val onAllowOverlay: () -> Unit = {},
    val onOpenAppInfo: () -> Unit = {},
    val onBattery: () -> Unit = {},
    val onGuardLog: () -> Unit = {},
    val onReelsChange: ((ReelsSettings) -> ReelsSettings) -> Unit = {},
    val onEditReels: () -> Unit = {},
    val onCancelReelsPending: () -> Unit = {},
    val onAllowReelsWatcher: () -> Unit = {},
)

/** What guarding saw and did ([GuardLog]), to copy into a message when it doesn't work on a phone. */
@Composable
private fun GuardLogDialog(log: String, onClear: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.alarms_guard_log_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.alarms_guard_log_intro), style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    Text(
                        log.ifBlank { stringResource(R.string.alarms_guard_log_empty) },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                context.getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("StudyPack guard log", log))
            }, enabled = log.isNotBlank()) {
                Text(stringResource(R.string.alarms_guard_log_copy))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onClear) { Text(stringResource(R.string.alarms_guard_log_clear)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.alarms_guard_log_close)) }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmsContent(
    state: AlarmsUiState,
    readiness: AlarmReadiness,
    nextPhoneAlarm: NextPhoneAlarm?,
    now: Long,
    actions: AlarmsActions,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.alarms_title)) },
                navigationIcon = { BackButton(actions.onBack) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = actions.onAdd,
                icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                text = { Text(stringResource(R.string.alarm_add)) },
            )
        },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 88.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(stringResource(R.string.alarms_intro), style = MaterialTheme.typography.bodyMedium)
            }
            state.active?.let { active ->
                item {
                    Notice(
                        text = stringResource(R.string.alarm_ringing_now, active.label.ifBlank { stringResource(R.string.alarm_ringing_title) }),
                        button = stringResource(R.string.alarm_answer_questions),
                        onClick = actions.onOpenRinging,
                        urgent = true,
                    )
                }
            }
            if (!readiness.notifications) {
                item { Notice(stringResource(R.string.alarm_need_notifications), stringResource(R.string.alarm_allow), actions.onAllowNotifications) }
            }
            if (!readiness.fullScreen) {
                item { Notice(stringResource(R.string.alarm_need_full_screen), stringResource(R.string.alarm_allow), actions.onAllowFullScreen) }
            }
            if (!readiness.exactAlarms) {
                item { Notice(stringResource(R.string.alarm_need_exact), stringResource(R.string.alarm_allow), actions.onAllowExactAlarms) }
            }
            if (!readiness.batteryUnrestricted && (state.alarms.any { it.enabled } || state.guard.enabled)) {
                item { Notice(stringResource(R.string.alarm_battery_hint), stringResource(R.string.alarm_battery_open), actions.onBattery, urgent = false) }
            }

            item { SectionHeader(stringResource(R.string.alarms_quiz_section), Modifier.padding(top = 4.dp)) }
            if (state.alarms.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.alarms_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(state.alarms, key = { it.id }) { alarm ->
                AlarmCard(alarm, state, now, actions)
            }

            item {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                SectionHeader(stringResource(R.string.alarms_guard_section))
            }
            item { GuardCard(state, readiness, nextPhoneAlarm, actions) }

            item {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                SectionHeader(stringResource(R.string.reels_section))
            }
            item { ReelsCard(state, readiness, actions) }
        }
    }
}

@Composable
private fun AlarmCard(alarm: QuizAlarm, state: AlarmsUiState, now: Long, actions: AlarmsActions) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .clickable { actions.onEdit(alarm) }
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    timeText(alarm.hour, alarm.minute),
                    style = MaterialTheme.typography.displaySmall.tabular,
                    fontWeight = FontWeight.Medium,
                    color = if (alarm.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    listOf(alarm.label, daysText(alarm.days)).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    rulesText(alarm.rules, state.packs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val next = alarm.nextTrigger(ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()))
                if (next != null) {
                    Text(
                        stringResource(R.string.alarm_rings, untilText(next.toInstant().toEpochMilli(), now)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Switch(checked = alarm.enabled, onCheckedChange = { actions.onToggle(alarm, it) })
        }
    }
}

@Composable
private fun GuardCard(state: AlarmsUiState, readiness: AlarmReadiness, nextPhoneAlarm: NextPhoneAlarm?, actions: AlarmsActions) {
    val guard = state.guard
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.alarms_guard_intro), style = MaterialTheme.typography.bodyMedium)
            SwitchRow(
                label = stringResource(R.string.alarms_guard_switch),
                checked = guard.enabled,
                onChange = { on -> actions.onGuardChange { it.copy(enabled = on) } },
            )
            if (guard.enabled && !readiness.notificationAccess) {
                Text(
                    stringResource(R.string.alarms_guard_needs_access),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = actions.onAllowNotificationAccess) { Text(stringResource(R.string.alarms_guard_allow_access)) }
                    TextButton(onClick = actions.onOpenAppInfo) { Text(stringResource(R.string.alarms_app_info)) }
                }
                Text(
                    stringResource(R.string.alarms_guard_restricted_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (guard.enabled && !readiness.overlay) {
                Text(stringResource(R.string.alarms_guard_needs_overlay), style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(onClick = actions.onAllowOverlay) { Text(stringResource(R.string.alarms_guard_allow_overlay)) }
            }
            if (guard.enabled) {
                TextButton(onClick = actions.onGuardLog) { Text(stringResource(R.string.alarms_guard_log_open)) }
            }
            SwitchRow(
                label = stringResource(R.string.alarms_guard_keep_sound),
                checked = guard.keepOtherAppSound,
                enabled = guard.enabled,
                onChange = { on -> actions.onGuardChange { it.copy(keepOtherAppSound = on) } },
            )
            Text(
                stringResource(if (guard.keepOtherAppSound) R.string.alarms_guard_keep_sound_on else R.string.alarms_guard_keep_sound_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = actions.onEditGuard)
                    .padding(vertical = 8.dp),
            ) {
                Text(stringResource(R.string.alarms_guard_rules), style = MaterialTheme.typography.bodyLarge)
                Text(
                    rulesText(guard.rules, state.packs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            nextPhoneAlarm?.let { next ->
                Text(
                    stringResource(
                        R.string.alarms_next_phone_alarm,
                        dateTimeText(next.triggerAt),
                        next.appName ?: next.packageName ?: stringResource(R.string.alarms_unknown_app),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { actions.onTry(null) }) { Text(stringResource(R.string.alarm_try)) }
        }
    }
}

/** The Instagram Reels lock: on or off, today's Reels time, and its time limits and questions. */
@Composable
private fun ReelsCard(state: AlarmsUiState, readiness: AlarmReadiness, actions: AlarmsActions) {
    val reels = state.reels
    val usage = ReelsBudget.forDay(state.reelsUsage, LocalDate.now().toEpochDay())
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.reels_intro), style = MaterialTheme.typography.bodyMedium)
            SwitchRow(
                label = stringResource(R.string.reels_switch),
                checked = reels.enabled,
                onChange = { on -> actions.onReelsChange { it.copy(enabled = on) } },
            )
            if (reels.enabled && !readiness.reelsWatcher) {
                Text(
                    stringResource(R.string.reels_needs_access),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = actions.onAllowReelsWatcher) { Text(stringResource(R.string.reels_allow_access)) }
                    TextButton(onClick = actions.onOpenAppInfo) { Text(stringResource(R.string.alarms_app_info)) }
                }
                Text(
                    stringResource(R.string.reels_restricted_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (reels.enabled) {
                val watched = (usage.watchedMs / 60_000).toInt()
                val left = ((usage.remainingMs(reels) + 59_999) / 60_000).toInt()
                Text(
                    pluralStringResource(R.plurals.reels_today_watched, watched, watched) + stringResource(R.string.module_summary_separator) +
                        if (usage.isLocked(reels)) stringResource(R.string.reels_today_locked) else pluralStringResource(R.plurals.reels_today_left, left, left),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(onClick = actions.onGuardLog) { Text(stringResource(R.string.alarms_guard_log_open)) }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = actions.onEditReels)
                    .padding(vertical = 8.dp),
            ) {
                Text(stringResource(R.string.reels_rules), style = MaterialTheme.typography.bodyLarge)
                Text(
                    reelsText(reels, state.packs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            state.reelsPending?.let { pending ->
                Text(
                    if (pending.enabled) stringResource(R.string.reels_pending, reelsText(pending, state.packs)) else stringResource(R.string.reels_pending_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = actions.onCancelReelsPending) { Text(stringResource(R.string.reels_pending_cancel)) }
            }
        }
    }
}

@Composable
private fun Notice(text: String, button: String, onClick: () -> Unit, urgent: Boolean = true) {
    Card(
        colors = if (urgent) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else {
            CardDefaults.cardColors()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            FilledTonalButton(onClick = onClick) { Text(button) }
        }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
