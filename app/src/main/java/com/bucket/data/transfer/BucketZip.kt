package com.bucket.data.transfer

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Zip read/write for .buk bundles (1.x uses JSZip with DEFLATE; both are interoperable). */
object BucketZip {
    fun read(bytes: ByteArray): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && !entry.name.endsWith("/")) {
                    val out = java.io.ByteArrayOutputStream()
                    while (true) {
                        val n = zip.read(buffer)
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                    }
                    entries[entry.name] = out.toByteArray()
                }
                zip.closeEntry()
            }
        }
        return entries
    }

    fun entryName(raw: String): String = raw.substringAfterLast('/')

    fun baseNameWithoutExtension(raw: String): String = entryName(raw).substringBeforeLast('.')

    fun extension(raw: String): String =
        entryName(raw).substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 }?.lowercase() ?: "png"

    class Writer(file: File) : Closeable {
        private val out = ZipOutputStream(BufferedOutputStream(FileOutputStream(file)))
        private val names = HashSet<String>()

        fun add(name: String, bytes: ByteArray) {
            out.putNextEntry(ZipEntry(unique(name)))
            out.write(bytes)
            out.closeEntry()
        }

        fun addStored(name: String, bytes: ByteArray) {
            val entry = ZipEntry(unique(name)).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
            }
            out.putNextEntry(entry)
            out.write(bytes)
            out.closeEntry()
        }

        fun addText(name: String, text: String) = add(name, text.toByteArray(Charsets.UTF_8))

        override fun close() = out.close()

        /** `ZipOutputStream` rejects duplicate names; 1.x (JSZip) let a later file replace the earlier one. */
        private fun unique(name: String): String {
            if (names.add(name)) return name
            val slash = name.lastIndexOf('/')
            val dot = name.lastIndexOf('.')
            val hasExt = dot > slash
            val base = if (hasExt) name.substring(0, dot) else name
            val ext = if (hasExt) name.substring(dot) else ""
            var n = 2
            while (true) {
                val candidate = "$base ($n)$ext"
                if (names.add(candidate)) return candidate
                n++
            }
        }
    }
}
