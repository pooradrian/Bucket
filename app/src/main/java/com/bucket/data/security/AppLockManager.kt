package com.bucket.data.security

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class AppLockManager(context: Context) {
    private val prefs = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(read())
    val config: StateFlow<AppLockConfig> = _config
    private val _locked = MutableStateFlow(_config.value.enabled && _config.value.credential != null)
    val locked: StateFlow<Boolean> = _locked
    private var stoppedAt: Long? = null

    fun save(next: AppLockConfig) {
        val clean = sanitize(next)
        write(clean)
        _config.value = clean
        if (!clean.enabled) _locked.value = false
    }

    fun verify(secret: String): Boolean {
        val credential = _config.value.credential ?: return false
        return AppLockCrypto.verify(secret, credential)
    }

    fun unlock() {
        _locked.value = false
    }

    fun lockNow() {
        val cfg = _config.value
        if (cfg.enabled && cfg.credential != null) _locked.value = true
    }

    fun onStop() {
        stoppedAt = SystemClock.elapsedRealtime()
    }

    fun onStart() {
        val cfg = _config.value
        val at = stoppedAt
        stoppedAt = null
        if (!cfg.enabled || _locked.value || at == null) return
        if (SystemClock.elapsedRealtime() - at >= cfg.timeoutSeconds * 1000L) _locked.value = true
    }

    private fun sanitize(cfg: AppLockConfig): AppLockConfig {
        val type = if (cfg.credentialType in AppLockConfig.TYPES) cfg.credentialType else AppLockConfig.TYPE_PIN
        val timeout = if (cfg.timeoutSeconds in AppLockConfig.TIMEOUTS) cfg.timeoutSeconds else 0
        val enabled = cfg.enabled && cfg.credential != null
        return cfg.copy(enabled = enabled, credentialType = type, timeoutSeconds = timeout)
    }

    private fun read(): AppLockConfig {
        val type = prefs.getString("credential_type", AppLockConfig.TYPE_PIN)
            ?.takeIf { it in AppLockConfig.TYPES } ?: AppLockConfig.TYPE_PIN
        val salt = prefs.getString("salt", null)
        val hash = prefs.getString("hash", null)
        val algorithm = prefs.getString("algorithm", null)
        val iterations = prefs.getInt("iterations", 0)
        val credential = if (!salt.isNullOrEmpty() && !hash.isNullOrEmpty() && !algorithm.isNullOrEmpty() && iterations > 0) {
            AppLockCredential(algorithm, salt, hash, iterations)
        } else {
            null
        }
        val timeout = prefs.getInt("timeout", 0).let { if (it in AppLockConfig.TIMEOUTS) it else 0 }
        return AppLockConfig(
            enabled = prefs.getBoolean("enabled", false) && credential != null,
            credentialType = type,
            credential = credential,
            biometrics = prefs.getBoolean("biometrics", false),
            timeoutSeconds = timeout,
            blockScreenshots = prefs.getBoolean("block_screenshots", false),
        )
    }

    private fun write(cfg: AppLockConfig) {
        val editor = prefs.edit()
        editor.putBoolean("enabled", cfg.enabled)
        editor.putString("credential_type", cfg.credentialType)
        editor.putBoolean("biometrics", cfg.biometrics)
        editor.putInt("timeout", cfg.timeoutSeconds)
        editor.putBoolean("block_screenshots", cfg.blockScreenshots)
        val credential = cfg.credential
        if (credential == null) {
            editor.remove("algorithm")
            editor.remove("salt")
            editor.remove("hash")
            editor.remove("iterations")
        } else {
            editor.putString("algorithm", credential.algorithm)
            editor.putString("salt", credential.salt)
            editor.putString("hash", credential.hash)
            editor.putInt("iterations", credential.iterations)
        }
        editor.apply()
    }
}
