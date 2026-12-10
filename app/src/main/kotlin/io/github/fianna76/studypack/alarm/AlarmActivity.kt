package io.github.fianna76.studypack.alarm

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.getSystemService
import io.github.fianna76.studypack.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.fianna76.studypack.ui.alarm.ChallengeScreen
import io.github.fianna76.studypack.ui.theme.StudyPackTheme

/**
 * The screen a ringing alarm opens, over the lock screen: the questions that turn it off, answered without unlocking. Back does nothing here;
 * leaving the screen leaves the alarm ringing (the notification brings it back).
 */
class AlarmActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        setContent {
            val darkTheme = isSystemInDarkTheme()
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                )
                onDispose {}
            }
            StudyPackTheme(darkTheme = darkTheme) {
                ChallengeScreen(
                    onClose = ::finishAndRemoveTask,
                    onOpenApp = ::openApp,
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

    /** Any touch on the questions keeps the alarm quiet for a while, so they can be read in peace. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        AlarmService.hush(this)
    }

    /** The app itself isn't shown over the lock screen, so ask to unlock first (only here, never to answer). */
    private fun openApp() {
        val open = {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finishAndRemoveTask()
        }
        val keyguard = getSystemService<KeyguardManager>()
        if (keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = open()
                },
            )
        } else {
            open()
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        /** Whether the questions are the screen in front right now ([AlarmService] brings them back if not). */
        val inFront = MutableStateFlow(false)

        fun intent(context: Context): Intent =
            Intent(context, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}
