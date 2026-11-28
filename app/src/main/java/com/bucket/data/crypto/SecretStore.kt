package com.bucket.data.crypto

import android.content.Context
import java.io.File

/** An empty file is a tombstone ("explicitly none"), so a cleared key is never re-imported from 1.x. */
class SecretStore(context: Context) {
    private val dir = File(context.filesDir, "next/secrets")
    private val box = KeystoreBox("bucket-next-secrets")

    private fun fileFor(name: String): File {
        require(name.matches(Regex("[A-Za-z0-9._-]+"))) { "Bad secret name" }
        return File(dir, name)
    }

    /** null = never set here; "" = explicitly cleared. */
    fun get(name: String): String? {
        val f = fileFor(name)
        if (!f.exists()) return null
        if (f.length() == 0L) return ""
        return box.read(f).toString(Charsets.UTF_8)
    }

    fun put(name: String, value: String) {
        val f = fileFor(name)
        if (value.isEmpty()) {
            dir.mkdirs()
            f.writeBytes(ByteArray(0))
        } else {
            box.write(f, value.toByteArray(Charsets.UTF_8))
        }
    }
}
