package io.github.fianna76.studypack.alarm

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A short on-phone log of what guarding the phone's other alarms saw and did (the other app's alarm notifications,
 * when the guard was set, whether StudyPack could start ringing), so a phone where it doesn't work can say why.
 * Kept in app-private storage, never sent anywhere; the user can copy it from the alarms screen.
 */
object GuardLog {
    private const val FILE = "guard-log.txt"
    private const val MAX_LINES = 120
    private val time = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    @Synchronized
    fun add(context: Context, message: String) {
        runCatching {
            val f = file(context)
            val stamp = time.format(Instant.now().atZone(ZoneId.systemDefault()))
            val lines = (if (f.exists()) f.readLines() else emptyList()) + "$stamp  ${message.replace('\n', ' ')}"
            f.writeText(lines.takeLast(MAX_LINES).joinToString("\n", postfix = "\n"))
        }
    }

    @Synchronized
    fun read(context: Context): String = runCatching { file(context).takeIf { it.exists() }?.readText() }.getOrNull().orEmpty()

    @Synchronized
    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
