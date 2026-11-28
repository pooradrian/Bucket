package com.bucket.data.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FieldCipherTest {
    // Produced by the RN app's own cpp/AesGcm.cpp (host g++), fixed key + nonce.
    private val keyHex = "030a11181f262d343b424950575e656c737a81888f969da4abb2b9c0c7ced5dc"
    private val stored = "a0a1a2a3a4a5a6a7a8a9aaab36ed0168cd9f2f413461a6fb0aef73d0aa0e4c0fe994c2464d913b594e5f46e9f4b334e2a9c0566db0322998cf3e37cb40"
    private val key get() = FieldCipher.parseDbKey(keyHex)

    @Test fun decryptsRnCiphertext() {
        assertEquals("Mira — 猫 🐱 says \"hi\"\nline2", FieldCipher.decryptField(key, stored))
    }

    @Test fun emptyStaysEmpty() {
        assertEquals("", FieldCipher.decryptField(key, ""))
        assertEquals("", FieldCipher.encryptField(key, ""))
    }

    @Test fun encryptRoundTripsInRnFormat() {
        val text = "Lyra 🐱 — ünïcödé"
        val a = FieldCipher.encryptField(key, text)
        val b = FieldCipher.encryptField(key, text)
        assertNotEquals("fresh nonce per call", a, b)
        assertEquals(a.lowercase(), a)
        assertEquals((12 + text.toByteArray().size + 16) * 2, a.length)
        assertEquals(text, FieldCipher.decryptField(key, a))
    }

    @Test fun tamperedTagFails() {
        val bad = stored.dropLast(2) + if (stored.endsWith("40")) "41" else "40"
        assertThrows(Exception::class.java) { FieldCipher.decryptField(key, bad) }
    }

    @Test fun rejectsBadKeys() {
        assertThrows(IllegalArgumentException::class.java) { FieldCipher.parseDbKey("abcd") }
        assertThrows(IllegalArgumentException::class.java) { FieldCipher.parseDbKey("zz".repeat(32)) }
    }

    @Test fun hexRoundTrip() {
        val bytes = ByteArray(256) { it.toByte() }
        assertEquals(bytes.toList(), FieldCipher.hexToBytes(FieldCipher.bytesToHex(bytes)).toList())
    }
}
