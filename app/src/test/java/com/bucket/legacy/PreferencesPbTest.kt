package com.bucket.legacy

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class PreferencesPbTest {
    private fun ByteArrayOutputStream.varint(v: Int) {
        var x = v
        while (x >= 0x80) { write((x and 0x7f) or 0x80); x = x ushr 7 }
        write(x)
    }
    private fun ByteArrayOutputStream.lenField(field: Int, bytes: ByteArray) {
        varint((field shl 3) or 2); varint(bytes.size); write(bytes)
    }
    private fun msg(block: ByteArrayOutputStream.() -> Unit) = ByteArrayOutputStream().apply(block).toByteArray()

    private fun entry(key: String, value: String) = msg {
        lenField(1, key.toByteArray())
        lenField(2, msg { lenField(5, value.toByteArray()) })
    }

    @Test fun parsesKeychainLayout() {
        // Same shape as the RN_KEYCHAIN.preferences_pb seen on the device; one value > 127 bytes (2-byte varint).
        val longValue = "A".repeat(126) + "==\n"
        val file = msg {
            lenField(1, entry("bucket-db-encryption:u", "dXNlcg==\n"))
            lenField(1, entry("bucket-db-encryption:p", longValue))
            lenField(1, entry("bucket-db-encryption:c", "KeystoreAESGCM_NoAuth"))
            // A non-string value (bool, Value field 1 varint) is skipped.
            lenField(1, msg { lenField(1, "flag".toByteArray()); lenField(2, msg { varint(1 shl 3); varint(1) }) })
        }
        val map = PreferencesPb.parseStrings(file)
        assertEquals(
            mapOf(
                "bucket-db-encryption:u" to "dXNlcg==\n",
                "bucket-db-encryption:p" to longValue,
                "bucket-db-encryption:c" to "KeystoreAESGCM_NoAuth",
            ),
            map,
        )
    }

    @Test fun emptyFile() {
        assertEquals(emptyMap<String, String>(), PreferencesPb.parseStrings(ByteArray(0)))
    }
}
