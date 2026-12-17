package com.bucket.ui.security

import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer

@Composable
fun AppLockHost(
    container: AppContainer,
    window: Window,
    content: @Composable (locked: Boolean) -> Unit,
) {
    val manager = container.appLock
    val config by manager.config.collectAsStateWithLifecycle()
    val locked by manager.locked.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, manager) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> manager.onStart()
                Lifecycle.Event.ON_STOP -> manager.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val blockScreenshots = config.blockScreenshots
    SideEffect {
        if (blockScreenshots) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    val showLock = locked && config.enabled && config.credential != null
    Box(Modifier.fillMaxSize()) {
        content(showLock)
        if (showLock) {
            AppLockScreen(
                config = config,
                onUnlocked = manager::unlock,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}
