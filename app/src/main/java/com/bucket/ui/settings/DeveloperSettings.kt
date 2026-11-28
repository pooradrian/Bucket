package com.bucket.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.AppContainer
import com.bucket.data.settings.AppSettings
import com.bucket.legacy.LegacyMigrator
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket

@Composable
internal fun DeveloperSettings(
    container: AppContainer,
    settings: AppSettings,
    onApply: (AppSettings) -> Unit,
    onLegacyProbe: () -> Unit,
    onOpenDebugger: () -> Unit,
) {
    val c = Bucket.colors
    val report by produceState<String?>(null) { value = container.db.kvDao().get(LegacyMigrator.MARKER_KEY) }

    BoolToggle(
        label = "Activity logging",
        note = "Logs user actions (no personal data). View in the debugger with the 'activity' command.",
        value = settings.debugLogging,
    ) { onApply(settings.copy(debugLogging = it)) }

    BucketCard(Modifier.pressable(onOpenDebugger)) {
        CardTitle("Open Debugger")
        CardSubtitle("CLI for testing prompts, API calls, and storage")
    }

    BucketCard {
        CardTitle("1.x import")
        CardSubtitle("Startup: ${container.migration.javaClass.simpleName}")
        Text(
            report ?: "…",
            color = c.textSecondary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    BucketCard(Modifier.pressable(onLegacyProbe)) {
        CardTitle("Legacy data probe")
        CardSubtitle("Read-only check of the 1.x keychain + database")
    }
}
