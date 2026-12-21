package io.github.fianna76.studypack

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.navigation3.runtime.NavKey
import io.github.fianna76.studypack.ui.importing.ImportHost
import io.github.fianna76.studypack.ui.navigation.AlarmEditRoute
import io.github.fianna76.studypack.ui.navigation.AlarmsRoute
import io.github.fianna76.studypack.ui.navigation.StudyPackNavigation
import io.github.fianna76.studypack.ui.theme.StudyPackTheme

class MainActivity : ComponentActivity() {

    /** A screen to open on top of the current one (from a notification, the alarm icon or "set an alarm"). */
    private val openRoute = mutableStateOf<NavKey?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)

        setContent {
            val darkTheme = isSystemInDarkTheme()
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { darkTheme },
                )
                onDispose {}
            }
            StudyPackTheme(darkTheme = darkTheme) {
                StudyPackNavigation(openRoute = openRoute.value, onRouteOpened = { openRoute.value = null })
                ImportHost()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Drive sync on open, at most every 5 minutes (nothing happens while sync is off).
        (application as StudyPackApplication).container.syncScheduler.onAppOpened()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        when (intent?.action) {
            ACTION_SHOW_QUIZ_ALARMS -> openRoute.value = AlarmsRoute
            ACTION_SHOW_FOCUS -> openRoute.value = io.github.fianna76.studypack.ui.navigation.FocusRoute
            ACTION_NEW_QUIZ_ALARM -> openRoute.value = AlarmEditRoute()
            else -> importFrom(intent)
        }
    }

    /** "Open with" (VIEW) and "Share" (SEND / SEND_MULTIPLE) carrying packs or PDFs. */
    private fun importFrom(intent: Intent?) {
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        if (uris.isEmpty()) {
            Toast.makeText(this, R.string.import_nothing, Toast.LENGTH_LONG).show()
            return
        }
        (application as StudyPackApplication).container.importCoordinator.enqueue(uris)
    }

    companion object {
        /** Opens the quiz alarms screen (the status bar's alarm, "show alarms"). */
        const val ACTION_SHOW_QUIZ_ALARMS = "io.github.fianna76.studypack.SHOW_QUIZ_ALARMS"

        /** Opens the focus timer (its notification). */
        const val ACTION_SHOW_FOCUS = "io.github.fianna76.studypack.SHOW_FOCUS"

        /** Opens a new quiz alarm in the editor ("set an alarm" without a time). */
        const val ACTION_NEW_QUIZ_ALARM = "io.github.fianna76.studypack.NEW_QUIZ_ALARM"

        // Same scrims enableEdgeToEdge() uses for 3-button navigation by default.
        private val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
