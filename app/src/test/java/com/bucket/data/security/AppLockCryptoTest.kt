package com.bucket.data.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockCryptoTest {
    @Test
    fun verifiesCorrectSecretAndRejectsWrongOne() {
        val credential = AppLockCrypto.create("2468")
        assertTrue(AppLockCrypto.verify("2468", credential))
        assertFalse(AppLockCrypto.verify("2469", credential))
        assertFalse(AppLockCrypto.verify("", credential))
    }

    @Test
    fun usesUniqueSaltPerCredential() {
        val a = AppLockCrypto.create("secret-pass")
        val b = AppLockCrypto.create("secret-pass")
        assertNotEquals(a.salt, b.salt)
        assertNotEquals(a.hash, b.hash)
        assertTrue(AppLockCrypto.verify("secret-pass", a))
        assertTrue(AppLockCrypto.verify("secret-pass", b))
    }

    @Test
    fun rejectsMalformedCredentials() {
        assertFalse(AppLockCrypto.verify("1234", AppLockCredential("PBKDF2WithHmacSHA256", "%%%", "%%%", 120_000)))
        assertFalse(AppLockCrypto.verify("1234", AppLockCredential("PBKDF2WithHmacSHA256", "AAAA", "AAAA", 0)))
    }
}
