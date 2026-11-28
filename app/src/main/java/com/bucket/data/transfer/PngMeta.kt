package com.bucket.data.transfer

import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Base64 → bytes → UTF-8 in both directions: 1.x went through atob/btoa (Latin-1), which mangled non-Latin-1
 * cards. `ccv3` is read too and preferred over `chara`; exports write both keywords.
 */
@OptIn(ExperimentalEncodingApi::class)
object PngMeta {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val KEYWORDS = setOf("chara", "ccv3")

    fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= 8 && SIGNATURE.indices.all { bytes[it] == SIGNATURE[it] }

    fun readCharaMetadata(bytes: ByteArray): String? {
        if (!isPng(bytes)) return null
        var chara: String? = null
        var ccv3: String? = null
        for (chunk in chunks(bytes)) {
            val (keyword, value) = readTextChunk(bytes, chunk) ?: continue
            val json = decode(value) ?: continue
            when (keyword) {
                "chara" -> chara = json
                "ccv3" -> ccv3 = json
            }
        }
        return ccv3 ?: chara
    }

    fun writeCharaMetadata(png: ByteArray, json: String, ccv3: String = json): ByteArray {
        require(isPng(png)) { "Not a valid PNG file" }
        val payloads = listOf("chara" to json, "ccv3" to ccv3)
        val newChunks = payloads.map { (keyword, value) ->
            val encoded = Base64.encode(value.toByteArray(StandardCharsets.UTF_8)).toByteArray(StandardCharsets.US_ASCII)
            val kw = keyword.toByteArray(StandardCharsets.US_ASCII)
            val data = ByteArray(kw.size + 1 + encoded.size)
            kw.copyInto(data)
            encoded.copyInto(data, kw.size + 1)
            chunk("tEXt".toByteArray(StandardCharsets.US_ASCII), data)
        }
        val existing = chunks(png)
        val iend = existing.firstOrNull { it.type == "IEND" }
        val out = java.io.ByteArrayOutputStream(png.size + newChunks.sumOf { it.size })
        out.write(SIGNATURE)
        for (chunk in existing) {
            if (iend != null && chunk.start >= iend.start) break
            if (chunk.type in setOf("tEXt", "zTXt", "iTXt") && readKeyword(png, chunk) in KEYWORDS) continue
            out.write(png, chunk.start, chunk.end - chunk.start)
        }
        newChunks.forEach(out::write)
        if (iend == null) out.write(chunk("IEND".toByteArray(StandardCharsets.US_ASCII), ByteArray(0)))
        else out.write(png, iend.start, png.size - iend.start)
        return out.toByteArray()
    }

    private data class Chunk(val type: String, val start: Int, val dataStart: Int, val dataEnd: Int, val end: Int)

    private fun chunks(bytes: ByteArray): List<Chunk> {
        val list = mutableListOf<Chunk>()
        var offset = 8
        while (offset + 8 <= bytes.size) {
            val length = readUInt32(bytes, offset)
            if (offset + 12L + length > bytes.size) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            val dataStart = offset + 8
            val dataEnd = dataStart + length.toInt()
            val end = dataEnd + 4
            list += Chunk(type, offset, dataStart, dataEnd, end)
            offset = end
            if (type == "IEND") break
        }
        return list
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun readKeyword(bytes: ByteArray, chunk: Chunk): String {
        var i = chunk.dataStart
        while (i < chunk.dataEnd && bytes[i] != 0.toByte()) i++
        return String(bytes, chunk.dataStart, i - chunk.dataStart, StandardCharsets.ISO_8859_1)
    }

    private fun readTextChunk(bytes: ByteArray, chunk: Chunk): Pair<String, ByteArray>? {
        if (chunk.type !in setOf("tEXt", "zTXt", "iTXt")) return null
        val keyword = readKeyword(bytes, chunk)
        var i = chunk.dataStart + keyword.length
        if (i >= chunk.dataEnd || bytes[i] != 0.toByte()) return null
        i++
        val value = when (chunk.type) {
            "tEXt" -> bytes.copyOfRange(i, chunk.dataEnd)
            "zTXt" -> {
                if (i >= chunk.dataEnd) return null
                inflate(bytes, i + 1, chunk.dataEnd) ?: return null
            }
            else -> {
                if (i + 1 >= chunk.dataEnd) return null
                val compressed = bytes[i].toInt() == 1
                i += 2
                while (i < chunk.dataEnd && bytes[i] != 0.toByte()) i++
                i++
                while (i < chunk.dataEnd && bytes[i] != 0.toByte()) i++
                i++
                if (i > chunk.dataEnd) return null
                if (compressed) inflate(bytes, i, chunk.dataEnd) ?: return null else bytes.copyOfRange(i, chunk.dataEnd)
            }
        }
        return keyword to value
    }

    private fun inflate(bytes: ByteArray, offset: Int, end: Int): ByteArray? = runCatching {
        val inflater = Inflater()
        inflater.setInput(bytes, offset, end - offset)
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buffer, 0, n)
        }
        inflater.end()
        out.toByteArray()
    }.getOrNull()

    private fun decode(value: ByteArray): String? = runCatching {
        val text = String(value, StandardCharsets.US_ASCII).filterNot { it.isWhitespace() }
        val padded = text + "=".repeat((4 - text.length % 4) % 4)
        String(Base64.decode(padded), StandardCharsets.UTF_8)
    }.getOrNull()

    private fun chunk(type: ByteArray, data: ByteArray): ByteArray {
        val crc = CRC32().apply {
            update(type)
            update(data)
        }.value
        val out = ByteArray(12 + data.size)
        out[0] = ((data.size ushr 24) and 0xFF).toByte()
        out[1] = ((data.size ushr 16) and 0xFF).toByte()
        out[2] = ((data.size ushr 8) and 0xFF).toByte()
        out[3] = (data.size and 0xFF).toByte()
        type.copyInto(out, 4)
        data.copyInto(out, 8)
        out[8 + data.size] = ((crc ushr 24) and 0xFF).toByte()
        out[9 + data.size] = ((crc ushr 16) and 0xFF).toByte()
        out[10 + data.size] = ((crc ushr 8) and 0xFF).toByte()
        out[11 + data.size] = (crc and 0xFF).toByte()
        return out
    }
}
