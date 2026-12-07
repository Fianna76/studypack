package io.github.fianna76.studypack

import android.app.Application
import io.github.fianna76.studypack.di.AppContainer
import kotlinx.coroutines.launch
import ru.noties.jlatexmath.JLatexMathAndroid

class StudyPackApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // LaTeX fonts load from the library's assets. Its init provider does this too; doing it
        // here as well keeps rendering working where providers are not started (tests).
        JLatexMathAndroid.init(this)
        // Schedules (or cancels) the hourly Drive sync to match its settings.
        container.syncScheduler.start()
        // Quiz alarms live in Android's alarm schedule; make sure it matches what is saved (cheap, and covers
        // anything a force stop cleared).
        container.applicationScope.launch { container.alarmScheduler.rescheduleAll() }
    }
}
