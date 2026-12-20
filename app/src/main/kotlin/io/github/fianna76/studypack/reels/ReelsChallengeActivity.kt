package io.github.fianna76.studypack.reels

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.fianna76.studypack.MainActivity
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.ui.alarm.ChallengeMode
import io.github.fianna76.studypack.ui.alarm.ChallengeScreen
import io.github.fianna76.studypack.ui.theme.StudyPackTheme
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The questions that cover Instagram once Reels lock ([ReelsWatcher] opens it). Answering them unlocks Reels for
 * another interval; "Leave Reels" (or Back) closes them and backs out of Reels, leaving the rest of Instagram open.
 * Going elsewhere is fine too: they come back the next time Reels are opened while still locked.
 */
class ReelsChallengeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = (application as StudyPackApplication).container.reelsStore
        setContent {
            val darkTheme = isSystemInDarkTheme()
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                )
                onDispose {}
            }
            val settings by store.settings.collectAsState(initial = ReelsSettings())
            StudyPackTheme(darkTheme = darkTheme) {
                ChallengeScreen(
                    onClose = ::finishAndRemoveTask,
                    onOpenApp = ::openApp,
                    mode = ChallengeMode.Reels(settings.intervalMinutes),
                    onLeave = ::leave,
                )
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

    private fun leave() {
        ReelsWatcher.leaveReels()
        finishAndRemoveTask()
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finishAndRemoveTask()
    }

    companion object {
        /** Whether the questions are the screen in front right now (the watcher doesn't open them twice). */
        val inFront = MutableStateFlow(false)

        fun intent(context: Context): Intent =
            Intent(context, ReelsChallengeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
