package com.bucket.legacy

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec

/**
 * react-native-keychain storage: `<service>:p` = Base64.DEFAULT ciphertext, `:c` = cipher name,
 * wrapped by the AndroidKeyStore key whose alias is the service name.
 * - `KeystoreAESGCM_NoAuth` / `KeystoreAESGCM`: `iv12 ‖ ct ‖ tag16`
 * - `KeystoreAESCBC` (older installs): `iv16 ‖ ct`, PKCS7
 * Entries are in `files/datastore/RN_KEYCHAIN.preferences_pb`, or `shared_prefs/RN_KEYCHAIN.xml`
 * on installs that never migrated. Keystore keys are per-UID: only readable as `com.bucket`.
 */
class LegacyKeychain(private val context: Context) {
    val prefsFile: File get() = File(context.filesDir, "datastore/RN_KEYCHAIN.preferences_pb")
    private val sharedPrefsFile: File get() = File(context.applicationInfo.dataDir, "shared_prefs/RN_KEYCHAIN.xml")

    fun hasStore(): Boolean = prefsFile.exists() || sharedPrefsFile.exists()

    fun entries(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (sharedPrefsFile.exists()) {
            context.getSharedPreferences("RN_KEYCHAIN", Context.MODE_PRIVATE).all.forEach { (k, v) ->
                if (v is String) out[k] = v
            }
        }
        // DataStore wins: the library migrates shared prefs into it and writes only there.
        if (prefsFile.exists()) out.putAll(PreferencesPb.parseStrings(prefsFile.readBytes()))
        return out
    }

    fun cipherName(service: String): String? = entries()["$service:c"]

    fun hasKeystoreAlias(alias: String): Boolean =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias)

    fun readPassword(service: String): String? {
        val all = entries()
        val stored = all["$service:p"] ?: return null
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = ks.getKey(service, null) as? SecretKey
            ?: error("No Keystore key under alias '$service'")
        val data = Base64.decode(stored, Base64.DEFAULT)
        val plain = when (val name = all["$service:c"]) {
            "KeystoreAESGCM_NoAuth", "KeystoreAESGCM" -> {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
                cipher.doFinal(data, 12, data.size - 12)
            }
            "KeystoreAESCBC" -> {
                val cipher = Cipher.getInstance("AES/CBC/PKCS7Padding")
                cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(data, 0, 16))
                cipher.doFinal(data, 16, data.size - 16)
            }
            else -> error("Unsupported keychain cipher: $name")
        }
        return plain.toString(Charsets.UTF_8)
    }

    companion object {
        const val DB_SERVICE = "bucket-db-encryption"
        const val PROVIDER_PREFIX = "bucket-provider-"
    }
}
