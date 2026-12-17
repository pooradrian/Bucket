package com.bucket

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.data.crash.CrashManager
import com.bucket.data.crash.CrashReport
import com.bucket.data.settings.AppSettings
import com.bucket.ui.App
import com.bucket.ui.SplashScreen
import com.bucket.ui.StartupScreen
import com.bucket.ui.security.AppLockHost
import com.bucket.ui.crash.CrashBackupCleanupDialog
import com.bucket.ui.crash.CrashPromptDialog
import androidx.fragment.app.FragmentActivity
import com.bucket.ui.theme.BucketTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf

private const val SPLASH_MIN_MS = 1500L

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as BucketApp
        setContent {
            var startup by remember { mutableStateOf<Startup>(Startup.Loading) }
            var crashReport by remember { mutableStateOf<CrashReport?>(null) }
            val splashStart = remember { SystemClock.elapsedRealtime() }
            var splashDone by remember { mutableStateOf(false) }
            var startupStep by remember { mutableIntStateOf(0) }
            var startupLabel by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                val res = app.start { step, label ->
                    startupStep = step
                    startupLabel = label
                }
                startup = res
                crashReport = when (res) {
                    is Startup.Ready -> res.pendingCrash
                    is Startup.Failed -> res.pendingCrash
                    Startup.Loading -> null
                }
            }
            LaunchedEffect(startup) {
                if (startup !is Startup.Loading) {
                    val remaining = SPLASH_MIN_MS - (SystemClock.elapsedRealtime() - splashStart)
                    if (remaining > 0) delay(remaining)
                    splashDone = true
                }
            }
            val splashProgress = if (startup is Startup.Loading) {
                startupStep / STARTUP_STEPS.toFloat()
            } else {
                1f
            }
            val splashLabel = when (startup) {
                is Startup.Ready -> "Done!"
                else -> startupLabel ?: "Starting up"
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
                if (!splashDone) {
                    SplashScreen(splashProgress, splashLabel)
                } else {
                    when (val s = startup) {
                        is Startup.Ready -> AppLockHost(s.container, window) { locked ->
                            App(s.container)
                            if (!locked) {
                                CrashPromptDialog(crashReport, s.container) {
                                    crashReport = null
                                    CrashManager.clearPendingCrash(applicationContext.filesDir)
                                }
                                CrashBackupCleanupDialog(cleanupCount, s.container.crashBackups) {
                                    s.container.dismissCrashCleanup()
                                }
                            }
                        }
                        else -> {
                            StartupScreen(s)
                            CrashPromptDialog(crashReport, null) {
                                crashReport = null
                                CrashManager.clearPendingCrash(applicationContext.filesDir)
                            }
                        }
                    }
                }
            }
        }
    }
}
