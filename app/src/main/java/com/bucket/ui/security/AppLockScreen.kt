package com.bucket.ui.security

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.security.AppLockConfig
import com.bucket.data.security.AppLockCrypto
import com.bucket.data.security.BiometricUnlock
import com.bucket.data.security.findActivity
import com.bucket.ui.OutlinedField
import com.bucket.ui.settings.SettingsButton
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AppLockScreen(
    config: AppLockConfig,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Bucket.colors
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.findActivity() }
    val isPin = config.credentialType == AppLockConfig.TYPE_PIN
    val biometricAvailable = remember(ctx, config.biometrics) { config.biometrics && BiometricUnlock.isAvailable(ctx) }
    val credential = config.credential
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun promptBiometric() {
        if (activity == null) return
        error = null
        BiometricUnlock.authenticate(
            activity = activity,
            negativeText = if (isPin) "Use PIN" else "Use password",
            onSuccess = onUnlocked,
            onFailure = { message -> if (message != null) error = message },
        )
    }

    LaunchedEffect(Unit) {
        if (biometricAvailable) promptBiometric()
    }

    fun submit() {
        if (credential == null || secret.isEmpty() || checking) return
        checking = true
        error = null
        val attempt = secret
        scope.launch {
            val ok = withContext(Dispatchers.Default) { AppLockCrypto.verify(attempt, credential) }
            checking = false
            if (ok) {
                secret = ""
                onUnlocked()
            } else {
                secret = ""
                error = if (isPin) "Incorrect PIN." else "Incorrect password."
            }
        }
    }

    BackHandler { }
    Column(
        modifier
            .fillMaxSize()
            .background(c.bgPrimary)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
                    }
                }
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Bucket is locked", color = c.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.size(8.dp))
        Text(
            if (isPin) "Enter your PIN to continue." else "Enter your password to continue.",
            color = c.textSecondary,
            fontSize = 14.sp,
        )
        Spacer(Modifier.size(24.dp))
        OutlinedField(
            label = if (isPin) "PIN" else "Password",
            value = secret,
            placeholder = if (isPin) "4–12 digits" else "Password",
            secret = true,
            numeric = isPin,
            onChange = { v ->
                secret = if (isPin) v.filter(Char::isDigit).take(12) else v.take(128)
                error = null
            },
        )
        if (error != null) {
            Text(error.orEmpty(), color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
        }
        SettingsButton(
            label = if (checking) "Checking…" else "Unlock",
            filled = true,
            enabled = secret.isNotEmpty() && !checking,
            modifier = Modifier.fillMaxWidth(),
            onClick = ::submit,
        )
        if (biometricAvailable) {
            Spacer(Modifier.size(12.dp))
            SettingsButton(
                label = "Unlock with biometrics",
                modifier = Modifier.fillMaxWidth(),
                onClick = ::promptBiometric,
            )
        }
    }
}
