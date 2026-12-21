package io.github.fianna76.studypack.reels

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.focus.FocusPhase
import io.github.fianna76.studypack.focus.FocusRun
import io.github.fianna76.studypack.ui.theme.StudyPackTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * A few seconds of breathing before Reels open, then a choice: close Instagram, or carry on. In the one sec study
 * (Grüning et al., PNAS 2023) the choice to dismiss was what cut app openings most. It shows how many times Reels have
 * been opened today, and the plan for the focus block going now, if one is.
 */
class ReelsPauseActivity : ComponentActivity() {

    private val container get() = (application as StudyPackApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val darkTheme = isSystemInDarkTheme()
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                )
                onDispose {}
            }
            val settings by container.reelsStore.settings.collectAsState(initial = null)
            val usage by container.reelsStore.usage.collectAsState(initial = null)
            val focus by container.focusStore.run.collectAsState(initial = null)
            StudyPackTheme(darkTheme = darkTheme) {
                val s = settings
                if (s != null) {
                    PauseScreen(
                        seconds = s.pauseSeconds,
                        attempts = usage?.takeIf { it.day == LocalDate.now().toEpochDay() }?.attempts ?: 1,
                        focus = focus?.takeIf { it.phase == FocusPhase.WORK },
                        onClose = ::close,
                        onContinue = ::carryOn,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        inFront.value = true
    }

    override fun onPause() {
        inFront.value = false
        super.onPause()
    }

    private fun close() {
        lifecycleScope.launch {
            container.reelsStore.recordPause(LocalDate.now().toEpochDay(), closed = true)
            ReelsWatcher.leaveReels()
            finishAndRemoveTask()
        }
    }

    private fun carryOn() {
        lifecycleScope.launch {
            container.reelsStore.recordPause(LocalDate.now().toEpochDay(), closed = false)
            ReelsWatcher.letThrough()
            finishAndRemoveTask()
        }
    }

    companion object {
        /** Whether the pause is the screen in front right now. */
        val inFront = MutableStateFlow(false)

        fun intent(context: Context): Intent =
            Intent(context, ReelsPauseActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

@Composable
private fun PauseScreen(seconds: Int, attempts: Int, focus: FocusRun?, onClose: () -> Unit, onContinue: () -> Unit) {
    var left by remember { mutableIntStateOf(seconds) }
    val scale = remember { Animatable(0.55f) }
    LaunchedEffect(seconds) {
        while (left > 0) {
            delay(1_000)
            left -= 1
        }
    }
    LaunchedEffect(Unit) {
        // Breathe in for 4 seconds, out for 4, for as long as the screen is up.
        while (true) {
            scale.animateTo(1f, tween(4_000, easing = FastOutSlowInEasing))
            scale.animateTo(0.55f, tween(4_000, easing = FastOutSlowInEasing))
        }
    }
    BackHandler(onBack = onClose)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            Text(stringResource(R.string.reels_pause_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Box(Modifier.size(180.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(180.dp)
                        .scale(scale.value)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                )
                Text(
                    stringResource(if (scale.targetValue > 0.8f) R.string.reels_pause_in else R.string.reels_pause_out),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Text(
                pluralStringResource(R.plurals.reels_pause_attempts, attempts, attempts),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            if (focus != null) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.reels_pause_focus, focus.task.ifEmpty { "…" }), style = MaterialTheme.typography.titleSmall)
                        if (focus.plan.isNotEmpty()) Text(stringResource(R.string.reels_pause_plan, focus.plan), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Button(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.reels_pause_close))
            }
            TextButton(onClick = onContinue, enabled = left == 0) {
                Text(if (left > 0) stringResource(R.string.reels_pause_wait, left) else stringResource(R.string.reels_pause_continue))
            }
        }
    }
}
