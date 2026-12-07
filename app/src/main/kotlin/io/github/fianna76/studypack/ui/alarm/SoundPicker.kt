package io.github.fianna76.studypack.ui.alarm

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.alarm.AlarmSound

/**
 * Choosing what StudyPack plays: one of the phone's alarm sounds (Android's own sound picker) or any audio file
 * (kept readable with a persisted permission). `null` is the phone's default alarm sound.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundPicker(sound: AlarmSound?, hint: String?, onChange: (AlarmSound?) -> Unit) {
    val context = LocalContext.current
    val systemPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
        onChange(uri?.takeUnless { it == Settings.System.DEFAULT_ALARM_ALERT_URI }?.let { AlarmSound(it.toString(), ringtoneTitle(context, it)) })
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // Without this the file can't be read when the alarm goes off (after a restart, say).
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        onChange(AlarmSound(uri.toString(), fileName(context, uri)))
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.alarm_sound), style = MaterialTheme.typography.bodyLarge)
        Text(
            sound?.title ?: stringResource(R.string.alarm_sound_default),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                    .putExtra(
                        RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                        sound?.uri?.toUri() ?: Settings.System.DEFAULT_ALARM_ALERT_URI,
                    )
                try {
                    systemPicker.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    filePicker.launch(arrayOf("audio/*"))
                }
            }) { Text(stringResource(R.string.alarm_sound_system)) }
            OutlinedButton(onClick = { filePicker.launch(arrayOf("audio/*")) }) { Text(stringResource(R.string.alarm_sound_file)) }
            if (sound != null) {
                TextButton(onClick = { onChange(null) }) { Text(stringResource(R.string.alarm_sound_reset)) }
            }
        }
        hint?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun ringtoneTitle(context: Context, uri: Uri): String =
    runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull()
        ?: uri.lastPathSegment.orEmpty()

private fun fileName(context: Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.substringBeforeLast('.') ?: uri.lastPathSegment.orEmpty()
