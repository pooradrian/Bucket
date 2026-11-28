package com.bucket

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.data.crash.CrashManager
import com.bucket.data.crash.CrashReport
import com.bucket.data.settings.AppSettings
import com.bucket.ui.App
import com.bucket.ui.StartupScreen
import com.bucket.ui.crash.CrashBackupCleanupDialog
import com.bucket.ui.crash.CrashPromptDialog
import com.bucket.ui.theme.BucketTheme
import kotlinx.coroutines.flow.flowOf

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as BucketApp
        setContent {
            var startup by remember { mutableStateOf<Startup>(Startup.Loading) }
            var crashReport by remember { mutableStateOf<CrashReport?>(null) }
            LaunchedEffect(Unit) {
                val res = app.start()
                startup = res
                crashReport = when (res) {
                    is Startup.Ready -> res.pendingCrash
                    is Startup.Failed -> res.pendingCrash
                    Startup.Loading -> null
                }
            }
            val ready = startup as? Startup.Ready
            val settings by remember(ready) { ready?.container?.settings ?: flowOf(AppSettings.DEFAULT) }
                .collectAsStateWithLifecycle(AppSettings.DEFAULT)
            val cleanupCount by remember(ready) { ready?.container?.crashCleanupCount ?: flowOf(null) }
                .collectAsStateWithLifecycle(null)
            LaunchedEffect(settings.themeMode) {
                val light = settings.themeMode == "light"
                val bars = if (light) {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            BucketTheme(settings) {
                when (val s = startup) {
                    is Startup.Ready -> App(s.container)
                    else -> StartupScreen(s)
                }
                CrashPromptDialog(crashReport, ready?.container) {
                    crashReport = null
                    CrashManager.clearPendingCrash(applicationContext.filesDir)
                }
                if (ready != null) {
                    CrashBackupCleanupDialog(cleanupCount, ready.container.crashBackups) {
                        ready.container.dismissCrashCleanup()
                    }
                }
            }
        }
    }
}
