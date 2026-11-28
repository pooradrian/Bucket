package com.bucket.data.rag

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

data class LocalModel(val name: String, val bytes: Long)

class ModelFiles(private val filesDir: File) {
    val modelsDir: File get() = File(filesDir, "models")

    fun modelPath(name: String): File? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || '/' in trimmed || ".." in trimmed) return null
        return File(modelsDir, trimmed)
    }

    fun listModels(): List<LocalModel> {
        val entries = modelsDir.listFiles() ?: return emptyList()
        return entries
            .filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
            .map { LocalModel(it.name, it.length()) }
            .sortedBy { it.name }
    }

    fun deleteModel(name: String) {
        val file = modelPath(name) ?: error("Invalid model name")
        if (file.exists() && !file.delete()) error("Could not delete $name")
    }

    fun modelExists(name: String): Boolean {
        val file = modelPath(name) ?: return false
        return file.isFile && file.length() > 0
    }

    fun importFromStream(rawName: String, copyTo: (File) -> Unit, cacheDir: File): LocalModel {
        val name = modelFileName(rawName)
        cacheDir.mkdirs()
        val temp = File.createTempFile("gguf_", ".tmp", cacheDir)
        try {
            copyTo(temp)
            if (!hasGgufMagic(temp)) {
                error("That file is not a GGUF model.")
            }
            modelsDir.mkdirs()
            val target = File(modelsDir, name)
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.inputStream().use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
            }
            return LocalModel(name, target.length())
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun importFromUri(context: Context, uri: Uri): LocalModel {
        val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i) else null
        } ?: uri.lastPathSegment ?: "model.gguf"
        return importFromStream(
            rawName = displayName,
            copyTo = { dst ->
                val input = context.contentResolver.openInputStream(uri) ?: error("Could not read the selected file.")
                input.use { src -> FileOutputStream(dst).use { out -> src.copyTo(out) } }
            },
            cacheDir = context.cacheDir,
        )
    }

    companion object {
        private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0) return "0 MB"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) String.format(Locale.US, "%.1f GB", mb / 1024.0)
            else String.format(Locale.US, "%.1f MB", mb)
        }

        fun modelFileName(raw: String): String {
            val base = raw.split('/', '\\').lastOrNull()?.takeIf { it.isNotEmpty() } ?: "model.gguf"
            val cleaned = base.replace(Regex("[^\\w.\\- ]+"), "_").replace(Regex("^\\.+"), "")
            val named = if (cleaned.lowercase(Locale.ROOT).endsWith(".gguf")) cleaned else "$cleaned.gguf"
            return if (named.isNotEmpty()) named.takeLast(96) else "model.gguf"
        }

        fun hasGgufMagic(file: File): Boolean = runCatching {
            if (!file.isFile || file.length() < GGUF_MAGIC.size) return@runCatching false
            val head = ByteArray(GGUF_MAGIC.size)
            FileInputStream(file).use { it.read(head) == GGUF_MAGIC.size } && head.contentEquals(GGUF_MAGIC)
        }.getOrDefault(false)
    }
}
