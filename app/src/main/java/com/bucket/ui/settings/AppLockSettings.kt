package com.bucket.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.data.security.AppLockConfig
import com.bucket.data.security.AppLockCrypto
import com.bucket.data.security.BiometricUnlock
import com.bucket.ui.OutlinedField
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface LockDialog {
    data object Enable : LockDialog
    data class Verify(val purpose: VerifyPurpose) : LockDialog
    data class Setup(val replacing: Boolean, val initialType: String) : LockDialog
}

private enum class VerifyPurpose { Change, Disable }

private val TIMEOUT_LABELS = mapOf(
    0 to "Now",
    60 to "1m",
    300 to "5m",
    900 to "15m",
    3600 to "1h",
)

@Composable
internal fun AppLockSettings(container: AppContainer) {
    val manager = container.appLock
    val config by manager.config.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val biometricAvailable = remember(ctx) { BiometricUnlock.isAvailable(ctx) }
    var dialog by remember { mutableStateOf<LockDialog?>(null) }

    if (!config.enabled) {
        MutedNote("Require a PIN or password to open Bucket. Cold launches always lock; you can also require re-unlocking after time away.")
        BoolToggle(
            label = "App lock",
            note = "You will choose a PIN or password next.",
            value = false,
            onChange = { if (it) dialog = LockDialog.Enable },
        )
    } else {
        BoolToggle(
            label = "App lock",
            note = "Currently protected by a ${if (config.credentialType == AppLockConfig.TYPE_PIN) "PIN" else "password"}.",
            value = true,
            onChange = { if (!it) dialog = LockDialog.Verify(VerifyPurpose.Disable) },
        )
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(
                label = "Change ${if (config.credentialType == AppLockConfig.TYPE_PIN) "PIN" else "password"}",
                modifier = Modifier.weight(1f),
                onClick = { dialog = LockDialog.Verify(VerifyPurpose.Change) },
            )
            SettingsButton(
                label = "Lock now",
                modifier = Modifier.weight(1f),
                onClick = manager::lockNow,
            )
        }

        SettingsSectionHeader("Unlocking")
        BoolToggle(
            label = "Unlock with biometrics",
            note = if (!biometricAvailable) {
                "Not available on this device, or no biometrics are enrolled in system settings."
            } else {
                "Offer fingerprint or face unlock. Your PIN or password is still required as a fallback."
            },
            value = config.biometrics && biometricAvailable,
            onChange = { on ->
                if (biometricAvailable) manager.save(config.copy(biometrics = on))
            },
        )

        SettingsSectionHeader("When to lock")
        OptionRow(
            label = "Auto-lock after leaving",
            note = "Locks when you return after this much time away. Cold launches always lock.",
            options = AppLockConfig.TIMEOUTS.map { it.toString() to TIMEOUT_LABELS.getValue(it) },
            value = config.timeoutSeconds.toString(),
            onChange = { key -> manager.save(config.copy(timeoutSeconds = key.toInt())) },
        )
        BoolToggle(
            label = "Block screenshots & recent apps",
            note = "Hides Bucket in the recent-apps switcher and blocks screenshots and screen recording.",
            value = config.blockScreenshots,
            onChange = { manager.save(config.copy(blockScreenshots = it)) },
        )
    }

    when (val d = dialog) {
        null -> Unit
        LockDialog.Enable -> SetupDialog(
            title = "Set up App Lock",
            confirmLabel = "Enable",
            initialType = AppLockConfig.TYPE_PIN,
            onDismiss = { dialog = null },
            onSave = { type, secret ->
                manager.save(
                    config.copy(
                        enabled = true,
                        credentialType = type,
                        credential = AppLockCrypto.create(secret),
                    ),
                )
                dialog = null
            },
        )
        is LockDialog.Verify -> VerifyDialog(
            config = config,
            purpose = d.purpose,
            onDismiss = { dialog = null },
            onVerified = {
                dialog = when (d.purpose) {
                    VerifyPurpose.Change -> LockDialog.Setup(replacing = true, initialType = config.credentialType)
                    VerifyPurpose.Disable -> {
                        manager.save(AppLockConfig())
                        null
                    }
                }
            },
        )
        is LockDialog.Setup -> SetupDialog(
            title = if (d.replacing) "Change ${if (d.initialType == AppLockConfig.TYPE_PIN) "PIN" else "password"}" else "Set up App Lock",
            confirmLabel = if (d.replacing) "Save" else "Enable",
            initialType = d.initialType,
            onDismiss = { dialog = null },
            onSave = { type, secret ->
                manager.save(
                    config.copy(
                        credentialType = type,
                        credential = AppLockCrypto.create(secret),
                    ),
                )
                dialog = null
            },
        )
    }
}

@Composable
private fun DialogFrame(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.cardRadius)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .clip(shape)
                .background(c.bgPrimary)
                .border(1.dp, c.borderPrimary, shape)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(title, color = c.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            content()
        }
    }
}

@Composable
private fun SetupDialog(
    title: String,
    confirmLabel: String,
    initialType: String,
    onDismiss: () -> Unit,
    onSave: (type: String, secret: String) -> Unit,
) {
    val c = Bucket.colors
    var type by remember { mutableStateOf(initialType) }
    var secret by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val isPin = type == AppLockConfig.TYPE_PIN

    fun normalize(v: String) = if (isPin) v.filter(Char::isDigit).take(12) else v.take(128)

    fun submit() {
        if (isPin) {
            if (secret.length !in 4..12) { error = "PIN must be 4 to 12 digits."; return }
            if (confirm != secret) { error = "PINs do not match."; return }
        } else {
            if (secret.length < 4) { error = "Password must be at least 4 characters."; return }
            if (confirm != secret) { error = "Passwords do not match."; return }
        }
        onSave(type, secret)
    }

    DialogFrame(title, onDismiss) {
        OptionRow(
            label = "Unlock with",
            options = listOf(AppLockConfig.TYPE_PIN to "PIN", AppLockConfig.TYPE_PASSWORD to "Password"),
            value = type,
            onChange = {
                type = it
                secret = ""
                confirm = ""
                error = null
            },
        )
        OutlinedField(
            label = if (isPin) "New PIN" else "New password",
            value = secret,
            placeholder = if (isPin) "4–12 digits" else "At least 4 characters",
            secret = true,
            numeric = isPin,
            onChange = { secret = normalize(it); error = null },
        )
        OutlinedField(
            label = if (isPin) "Confirm PIN" else "Confirm password",
            value = confirm,
            placeholder = "Enter again",
            secret = true,
            numeric = isPin,
            onChange = { confirm = normalize(it); error = null },
        )
        if (error != null) {
            Text(error.orEmpty(), color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton("Cancel", modifier = Modifier.weight(1f), onClick = onDismiss)
            SettingsButton(confirmLabel, filled = true, modifier = Modifier.weight(1f), onClick = ::submit)
        }
    }
}

@Composable
private fun VerifyDialog(
    config: AppLockConfig,
    purpose: VerifyPurpose,
    onDismiss: () -> Unit,
    onVerified: () -> Unit,
) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val isPin = config.credentialType == AppLockConfig.TYPE_PIN
    val credential = config.credential
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun submit() {
        if (credential == null || secret.isEmpty() || busy) return
        busy = true
        error = null
        val attempt = secret
        scope.launch {
            val ok = withContext(Dispatchers.Default) { AppLockCrypto.verify(attempt, credential) }
            busy = false
            if (ok) onVerified()
            else {
                secret = ""
                error = if (isPin) "Incorrect PIN." else "Incorrect password."
            }
        }
    }

    val title = if (purpose == VerifyPurpose.Change) {
        "Confirm current ${if (isPin) "PIN" else "password"}"
    } else {
        "Disable App Lock"
    }

    DialogFrame(title, onDismiss) {
        if (purpose == VerifyPurpose.Disable) {
            MutedNote("Enter your ${if (isPin) "PIN" else "password"} to turn off the app lock.")
        }
        OutlinedField(
            label = if (isPin) "Current PIN" else "Current password",
            value = secret,
            placeholder = if (isPin) "PIN" else "Password",
            secret = true,
            numeric = isPin,
            onChange = { v ->
                secret = if (isPin) v.filter(Char::isDigit).take(12) else v.take(128)
                error = null
            },
        )
        if (error != null) {
            Text(error.orEmpty(), color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton("Cancel", modifier = Modifier.weight(1f), onClick = onDismiss)
            SettingsButton(
                label = if (busy) "Checking…" else if (purpose == VerifyPurpose.Change) "Continue" else "Disable",
                filled = true,
                danger = purpose == VerifyPurpose.Disable,
                enabled = secret.isNotEmpty() && !busy,
                modifier = Modifier.weight(1f),
                onClick = ::submit,
            )
        }
    }
}
