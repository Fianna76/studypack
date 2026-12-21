package io.github.fianna76.studypack.ui.alarm

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.ui.components.MathText
import io.github.fianna76.studypack.ui.quiz.AnswerDetails
import io.github.fianna76.studypack.ui.quiz.WhyNot
import io.github.fianna76.studypack.ui.quiz.LETTERS
import io.github.fianna76.studypack.ui.quiz.OptionCard
import io.github.fianna76.studypack.ui.quiz.OptionLook
import io.github.fianna76.studypack.ui.theme.StudyTheme
import io.github.fianna76.studypack.ui.theme.tabular
import kotlinx.coroutines.delay
import java.util.Date

/** What the questions are for: turning off a ringing alarm, or unlocking Instagram Reels. */
sealed interface ChallengeMode {
    data object Alarm : ChallengeMode

    /** Unlocking Reels for another [minutes] of watching. */
    data class Reels(val minutes: Int) : ChallengeMode
}

@Composable
fun ChallengeScreen(
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
    mode: ChallengeMode = ChallengeMode.Alarm,
    onLeave: () -> Unit = {},
    viewModel: ChallengeViewModel = viewModel(
        factory = if (mode is ChallengeMode.Reels) ChallengeViewModel.ReelsFactory else ChallengeViewModel.Factory,
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ChallengeContent(
        state = state,
        onChoose = viewModel::choose,
        onNext = viewModel::next,
        onShowOptions = viewModel::showOptions,
        onTurnOffWithoutQuestions = viewModel::turnOffWithoutQuestions,
        onClose = onClose,
        onOpenApp = onOpenApp,
        mode = mode,
        onLeave = onLeave,
    )
}

@Composable
fun ChallengeContent(
    state: ChallengeUiState,
    onChoose: (Int) -> Unit,
    onNext: () -> Unit,
    onTurnOffWithoutQuestions: () -> Unit,
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
    now: Long? = null,
    mode: ChallengeMode = ChallengeMode.Alarm,
    /** Reels only: back out of Reels instead of answering (the rest of Instagram stays open). */
    onLeave: () -> Unit = {},
    onShowOptions: () -> Unit = {},
) {
    val reels = mode is ChallengeMode.Reels
    // Back must not be a way out while the alarm rings; for Reels it leaves Reels (it never unlocks them).
    BackHandler(enabled = !state.finished && !state.notRinging) { if (reels) onLeave() }
    when {
        state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        state.notRinging -> Message(
            title = stringResource(if (reels) R.string.reels_not_locked_title else R.string.alarm_not_ringing_title),
            body = stringResource(if (reels) R.string.reels_not_locked_body else R.string.alarm_not_ringing_body),
            icon = if (reels) R.drawable.ic_hourglass else R.drawable.ic_alarm,
        ) {
            Button(onClick = onClose) { Text(stringResource(R.string.alarm_close)) }
        }
        state.cooldownMs > 0 && state.question == null -> Message(
            title = stringResource(R.string.reels_cooldown_title),
            body = pluralStringResource(R.plurals.reels_cooldown_body, minutesLeft(state.cooldownMs), minutesLeft(state.cooldownMs)),
            icon = R.drawable.ic_hourglass,
        ) {
            Button(onClick = onLeave) { Text(stringResource(R.string.reels_leave)) }
        }
        state.finished && (state.noQuestions || state.question == null || !state.answered) -> Finished(state, mode, onClose, onOpenApp)
        state.noQuestions -> Message(
            title = stringResource(R.string.alarm_no_questions_title),
            body = stringResource(if (reels) R.string.reels_no_questions_body else R.string.alarm_no_questions_body),
            icon = if (reels) R.drawable.ic_hourglass else R.drawable.ic_alarm,
        ) {
            Button(onClick = onTurnOffWithoutQuestions) { Text(stringResource(if (reels) R.string.reels_unlock else R.string.alarm_turn_off)) }
            if (reels) OutlinedButton(onClick = onLeave) { Text(stringResource(R.string.reels_leave)) }
        }
        else -> QuestionPage(state, mode, onChoose, onNext, onClose, onOpenApp, onLeave, now, onShowOptions)
    }
}

private fun minutesLeft(ms: Long): Int = ((ms + 59_999) / 60_000).toInt().coerceAtLeast(1)

@Composable
private fun QuestionPage(
    state: ChallengeUiState,
    mode: ChallengeMode,
    onChoose: (Int) -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
    onLeave: () -> Unit,
    now: Long?,
    onShowOptions: () -> Unit = {},
) {
    val question = state.question ?: return
    val scroll = rememberScrollState()
    LaunchedEffect(question.question.key) { scroll.scrollTo(0) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    if (showDone) {
        Finished(state, mode, onClose, onOpenApp)
        return
    }
    Scaffold(
        topBar = { Header(state, mode, now) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode is ChallengeMode.Reels && !state.finished) {
                        OutlinedButton(onClick = onLeave, modifier = Modifier.heightIn(min = 56.dp)) {
                            Text(stringResource(R.string.reels_leave))
                        }
                    }
                    Button(
                        onClick = { if (state.finished) showDone = true else onNext() },
                        enabled = state.answered,
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                    ) {
                        Text(stringResource(if (state.finished) R.string.alarm_done else R.string.alarm_next_question))
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.topicName?.let {
                Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            MathText(question.question.prompt, style = MaterialTheme.typography.titleLarge)
            if (!state.optionsShown) {
                Text(stringResource(R.string.quiz_recall_first), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = onShowOptions, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.quiz_show_answers))
                }
            } else Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                question.options.forEachIndexed { i, text ->
                    OptionCard(
                        letter = LETTERS[i],
                        text = text,
                        look = when {
                            state.answer == null -> OptionLook.NORMAL
                            i == question.correctIndex -> OptionLook.RIGHT
                            i == state.answer -> OptionLook.WRONG
                            else -> OptionLook.DIMMED
                        },
                        enabled = !state.answered,
                        onClick = { onChoose(i) },
                    )
                }
            }
            if (state.answered) {
                val colors = StudyTheme.colors
                Text(
                    when {
                        state.answeredRight -> stringResource(R.string.quiz_right)
                        else -> stringResource(R.string.quiz_wrong, LETTERS[question.correctIndex])
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (state.answeredRight) colors.right else colors.wrong,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                val chosen = state.answer
                if (!state.answeredRight && chosen != null) {
                    question.question.whyWrong(question.optionOrder[chosen])?.let { WhyNot(LETTERS[chosen], it) }
                }
                AnswerDetails(
                    modelAnswer = question.question.modelAnswer,
                    explanation = question.question.explanation,
                    sayIt = question.question.sayIt,
                    source = null,
                )
            }
        }
    }
}

/** The time, the alarm's label and how far the answers have got. */
@Composable
private fun Header(state: ChallengeUiState, mode: ChallengeMode, fixedNow: Long?) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(fixedNow ?: System.currentTimeMillis()) }
    if (fixedNow == null) {
        LaunchedEffect(Unit) {
            while (true) {
                now = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }
    val rules = state.rules
    val progress = state.progress
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(if (mode is ChallengeMode.Reels) R.drawable.ic_hourglass else R.drawable.ic_alarm),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    DateFormat.getTimeFormat(context).format(Date(now)),
                    style = MaterialTheme.typography.displaySmall.tabular,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Text(
                state.label.ifBlank { stringResource(R.string.alarm_ringing_title) },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (mode is ChallengeMode.Reels) {
                Text(
                    pluralStringResource(R.plurals.reels_lock_explain, mode.minutes, mode.minutes),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                pluralStringResource(R.plurals.alarm_progress_right, rules.requiredCorrect, progress.correct.coerceAtMost(rules.requiredCorrect), rules.requiredCorrect),
                style = MaterialTheme.typography.bodyLarge.tabular,
            )
            if (rules.maxWrong > 0) {
                Text(
                    pluralStringResource(R.plurals.alarm_progress_wrong, rules.maxWrong, progress.wrong.coerceAtMost(rules.maxWrong), rules.maxWrong),
                    style = MaterialTheme.typography.bodyMedium.tabular,
                )
            }
            LinearProgressIndicator(
                progress = { (progress.correct.toFloat() / rules.requiredCorrect).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun Finished(state: ChallengeUiState, mode: ChallengeMode, onClose: () -> Unit, onOpenApp: () -> Unit) {
    if (mode is ChallengeMode.Reels) {
        Message(
            title = stringResource(R.string.reels_unlocked_title),
            body = pluralStringResource(R.plurals.reels_unlocked_body, mode.minutes, mode.minutes),
            icon = R.drawable.ic_check,
        ) {
            Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.reels_back_to_reels)) }
            OutlinedButton(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.alarm_open_app)) }
        }
        return
    }
    val body = when {
        state.noQuestions -> stringResource(R.string.alarm_off_no_questions)
        state.endedByWrong -> pluralStringResource(R.plurals.alarm_off_wrong, state.progress.wrong, state.progress.wrong)
        else -> pluralStringResource(R.plurals.alarm_off_right, state.progress.correct, state.progress.correct)
    }
    Message(title = stringResource(R.string.alarm_off_title), body = body, icon = R.drawable.ic_check) {
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.alarm_close)) }
        OutlinedButton(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.alarm_open_app)) }
    }
}

@Composable
private fun Message(title: String, body: String, icon: Int = R.drawable.ic_alarm, actions: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            Text(
                title,
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp),
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) { actions() }
        }
    }
}
