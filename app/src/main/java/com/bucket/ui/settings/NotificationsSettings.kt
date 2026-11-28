package com.bucket.ui.settings

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.AppContainer
import com.bucket.data.settings.AppSettings
import com.bucket.ui.theme.Bucket
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NotificationsSettings(
    container: AppContainer,
    settings: AppSettings,
    onApply: (AppSettings) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = Bucket.colors

    val ringtonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val picked: Uri? = result.data?.let { data ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
        }
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val nextSound = if (picked == null || picked == defaultUri) "" else picked.toString()
        scope.launch {
            val latest = container.settingsStore.load()
            onApply(latest.copy(notificationSound = nextSound))
            container.notifier.playSound(nextSound.ifEmpty { null }) {
                Toast.makeText(ctx, "Could not play that notification sound.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val soundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val localUri = withContext(Dispatchers.IO) {
                runCatching {
                    val displayName = ctx.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val i = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && cursor.moveToFirst()) cursor.getString(i) else null
                    }
                    val sanitized = displayName
                        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        ?.trim('_')
                        ?.takeIf { it.isNotEmpty() }
                        ?: "notification_sound.m4a"
                    val dir = File(ctx.filesDir, "notification_sounds").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    ctx.filesDir.listFiles { _, n -> n.startsWith("notification_sound.") }?.forEach { it.delete() }
                    val out = File(dir, sanitized)
                    val input = ctx.contentResolver.openInputStream(uri)
                        ?: ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.createInputStream()
                        ?: error("Could not read file")
                    input.use { stream -> out.outputStream().use { stream.copyTo(it) } }
                    if (out.length() <= 0L) error("Empty audio file")
                    Uri.fromFile(out).toString()
                }.getOrNull()
            }
            if (localUri == null) {
                Toast.makeText(ctx, "Could not use that file as a notification sound.", Toast.LENGTH_SHORT).show()
            } else {
                val latest = container.settingsStore.load()
                onApply(latest.copy(notificationSound = localUri))
                container.notifier.playSound(localUri) {
                    Toast.makeText(ctx, "Could not play that audio file.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    OptionRow(
        label = "Chat completion alert",
        note = "Notify when a message finishes generating.",
        options = listOf("off" to "Off", "vibrate" to "Vibrate", "sound" to "Sound", "both" to "Both"),
        value = settings.notificationMode,
        onChange = { onApply(settings.copy(notificationMode = it)) },
    )

    Text("Notification sound", color = c.textPrimary, fontSize = 14.sp, modifier = Modifier.padding(bottom = 2.dp))
    MutedNote("Sound played when a message finishes generating.")
    val currentName = when {
        settings.notificationSound.isEmpty() -> "System default"
        settings.notificationSound.startsWith("content://") ->
            runCatching { RingtoneManager.getRingtone(ctx, Uri.parse(settings.notificationSound))?.getTitle(ctx) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: "System sound"
        else -> runCatching { Uri.decode(settings.notificationSound.substringAfterLast('/')) }.getOrElse { settings.notificationSound.substringAfterLast('/') }
    }
    Text("Current: $currentName", color = c.textMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton("System sound...", modifier = Modifier.weight(1f)) {
            val existing = settings.notificationSound.takeIf { it.startsWith("content://") }?.let(Uri::parse)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing)
            }
            runCatching { ringtonePicker.launch(intent) }.onFailure {
                Toast.makeText(ctx, "No system sound picker available.", Toast.LENGTH_SHORT).show()
            }
        }
        SettingsButton("Audio file...", modifier = Modifier.weight(1f)) {
            soundPicker.launch(arrayOf("audio/*", "application/ogg"))
        }
    }
    Spacer(Modifier.size(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton("Test", modifier = Modifier.weight(1f)) {
            container.notifier.playSound(settings.notificationSound.ifEmpty { null }) {
                Toast.makeText(ctx, "Could not play notification sound.", Toast.LENGTH_SHORT).show()
            }
        }
        SettingsButton("Default", enabled = settings.notificationSound.isNotEmpty(), modifier = Modifier.weight(1f)) {
            onApply(settings.copy(notificationSound = ""))
        }
    }
    if (settings.notificationMode == "off" && settings.notificationSound.isNotEmpty()) {
        Spacer(Modifier.size(8.dp))
        MutedNote("Chat completion alert is currently Off — pick Sound or Both above to hear it on replies.")
    }
}
