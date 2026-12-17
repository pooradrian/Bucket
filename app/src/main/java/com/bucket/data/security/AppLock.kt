package com.bucket.data.security

import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.security.spec.InvalidKeySpecException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

data class AppLockCredential(
    val algorithm: String,
    val salt: String,
    val hash: String,
    val iterations: Int,
)

data class AppLockConfig(
    val enabled: Boolean = false,
    val credentialType: String = "pin",
    val credential: AppLockCredential? = null,
    val biometrics: Boolean = false,
    val timeoutSeconds: Int = 0,
    val blockScreenshots: Boolean = false,
) {
    companion object {
        const val TYPE_PIN = "pin"
        const val TYPE_PASSWORD = "password"
        val TYPES = setOf(TYPE_PIN, TYPE_PASSWORD)
        val TIMEOUTS = listOf(0, 60, 300, 900, 3600)
    }
}

@OptIn(ExperimentalEncodingApi::class)
object AppLockCrypto {
    private const val ITERATIONS = 120_000
    private const val SHA256 = "PBKDF2WithHmacSHA256"
    private const val SHA1 = "PBKDF2WithHmacSHA1"

    fun create(secret: String): AppLockCredential {
        val algorithm = try {
            SecretKeyFactory.getInstance(SHA256)
            SHA256
        } catch (_: NoSuchAlgorithmException) {
            SHA1
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = derive(secret, salt, ITERATIONS, algorithm)
        return AppLockCredential(
            algorithm = algorithm,
            salt = Base64.encode(salt),
            hash = Base64.encode(hash),
            iterations = ITERATIONS,
        )
    }

    fun verify(secret: String, credential: AppLockCredential): Boolean {
        val salt = runCatching { Base64.decode(credential.salt) }.getOrNull() ?: return false
        val expected = runCatching { Base64.decode(credential.hash) }.getOrNull() ?: return false
        val actual = runCatching { derive(secret, salt, credential.iterations, credential.algorithm) }.getOrNull() ?: return false
        return MessageDigest.isEqual(expected, actual)
    }

    private fun derive(secret: String, salt: ByteArray, iterations: Int, algorithm: String): ByteArray {
        if (iterations <= 0) throw InvalidKeySpecException("Invalid iteration count")
        val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded
    }
}
