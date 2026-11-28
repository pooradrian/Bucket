package com.bucket.data.crypto

import android.content.Context
import java.io.File
import java.security.SecureRandom

/** The 32-byte field key (on updates: the 1.x key), wrapped under this app's own Keystore alias. */
class DbKeyStore(context: Context) {
    private val file = File(context.filesDir, "next/db_key")
    private val box = KeystoreBox(ALIAS)

    fun exists(): Boolean = file.exists()

    fun load(): ByteArray = box.read(file).also { check(it.size == 32) { "Stored DB key has ${it.size} bytes" } }

    fun store(key: ByteArray) {
        require(key.size == 32)
        box.write(file, key)
    }

    fun createNew(): ByteArray = ByteArray(32).also(SecureRandom()::nextBytes).also(::store)

    companion object {
        const val ALIAS = "bucket-next-db-key"
    }
}
