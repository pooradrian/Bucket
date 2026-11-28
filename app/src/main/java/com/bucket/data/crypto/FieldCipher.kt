package com.bucket.data.crypto

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 1.x format: AES-256-GCM, no AAD, lowercase hex of `nonce12 ‖ ct ‖ tag16`; "" is stored as-is. */
object FieldCipher {
    private const val NONCE_LEN = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()
    private val HEX = "0123456789abcdef".toCharArray()

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd-length hex" }
        return ByteArray(hex.length / 2) { i ->
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex at ${i * 2}" }
            ((hi shl 4) or lo).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        bytes.forEachIndexed { i, b ->
            out[i * 2] = HEX[(b.toInt() shr 4) and 0xf]
            out[i * 2 + 1] = HEX[b.toInt() and 0xf]
        }
        return String(out)
    }

    /** The 1.x keychain stores the DB key as 64 hex chars. */
    fun parseDbKey(hex: String): ByteArray {
        val key = hexToBytes(hex.trim())
        require(key.size == 32) { "DB key is ${key.size} bytes, expected 32" }
        return key
    }

    fun decryptField(key: ByteArray, stored: String): String {
        if (stored.isEmpty()) return stored
        val data = hexToBytes(stored)
        require(data.size >= NONCE_LEN + TAG_BITS / 8) { "Ciphertext too short" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, data, 0, NONCE_LEN))
        return cipher.doFinal(data, NONCE_LEN, data.size - NONCE_LEN).toString(Charsets.UTF_8)
    }

    fun encryptField(key: ByteArray, plaintext: String): String {
        if (plaintext.isEmpty()) return plaintext
        val nonce = ByteArray(NONCE_LEN).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        return bytesToHex(nonce + cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
    }
}

class FieldCrypto(private val key: ByteArray) {
    init {
        require(key.size == 32)
    }

    fun encrypt(plaintext: String): String = FieldCipher.encryptField(key, plaintext)
    fun decrypt(stored: String): String = FieldCipher.decryptField(key, stored)
}
