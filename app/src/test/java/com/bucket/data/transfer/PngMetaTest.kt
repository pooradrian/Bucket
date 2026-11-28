package com.bucket.data.transfer

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalEncodingApi::class)
class PngMetaTest {
    private val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    @Test fun rejectsNonPng() {
        assertFalse(PngMeta.isPng("not a png".toByteArray()))
        assertNull(PngMeta.readCharaMetadata("not a png".toByteArray()))
    }

    @Test fun writesAndReadsUtf8Metadata() {
        val card = """{"name":"猫 🐱","description":"Mira — naïve"}"""
        val png = PngMeta.writeCharaMetadata(png(), card)
        assertEquals(card, PngMeta.readCharaMetadata(png))
    }

    @Test fun charaChunkIsBase64OfUtf8() {
        val card = """{"name":"猫"}"""
        val png = PngMeta.writeCharaMetadata(png(), card)
        val chunks = tEXtChunks(png)
        assertEquals(setOf("chara", "ccv3"), chunks.keys)
        for (value in chunks.values) {
            assertEquals(card, String(Base64.decode(value), StandardCharsets.UTF_8))
        }
    }

    @Test fun prefersCcv3Chunk() {
        val png = PngMeta.writeCharaMetadata(png(), """{"spec":"chara_card_v2"}""", """{"spec":"chara_card_v3"}""")
        assertEquals("""{"spec":"chara_card_v3"}""", PngMeta.readCharaMetadata(png))
        val charaOnly = pngWith(textChunk("chara", """{"spec":"chara_card_v2"}"""))
        assertEquals("""{"spec":"chara_card_v2"}""", PngMeta.readCharaMetadata(charaOnly))
    }

    @Test fun repeatedWritesKeepOneChunkPerKeyword() {
        var png = png()
        repeat(3) { i -> png = PngMeta.writeCharaMetadata(png, """{"n":$i}""") }
        val chunks = tEXtChunks(png)
        assertEquals(setOf("chara", "ccv3"), chunks.keys)
        assertEquals("""{"n":2}""", PngMeta.readCharaMetadata(png))
    }

    @Test fun keepsImageChunksAndAddsMetadataBeforeIend() {
        val png = PngMeta.writeCharaMetadata(png(), """{"name":"x"}""")
        val types = chunkTypes(png)
        assertEquals(listOf("IHDR", "IDAT", "tEXt", "tEXt", "IEND"), types)
    }

    @Test fun missingIendGetsOne() {
        val noIend = png().copyOfRange(0, png().size - 12)
        val png = PngMeta.writeCharaMetadata(noIend, """{"name":"x"}""")
        assertEquals("IEND", chunkTypes(png).last())
        assertTrue(PngMeta.readCharaMetadata(png)!!.contains("\"name\""))
    }

    @Test fun refusesToWriteToNonPng() {
        try {
            PngMeta.writeCharaMetadata("nope".toByteArray(), "{}")
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun png(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(signature)
        out.write(chunk("IHDR", ByteArray(13) { if (it == 3) 8 else 0 }))
        out.write(chunk("IDAT", byteArrayOf(1, 2, 3, 4)))
        out.write(chunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun pngWith(extra: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(signature)
        out.write(chunk("IHDR", ByteArray(13) { if (it == 3) 8 else 0 }))
        out.write(extra)
        out.write(chunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun textChunk(keyword: String, json: String): ByteArray {
        val kw = keyword.toByteArray(StandardCharsets.US_ASCII)
        val encoded = Base64.encode(json.toByteArray(StandardCharsets.UTF_8)).toByteArray(StandardCharsets.US_ASCII)
        return chunk("tEXt", kw + byteArrayOf(0) + encoded)
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }.value
        val out = ByteArray(12 + data.size)
        out[0] = ((data.size ushr 24) and 0xFF).toByte()
        out[1] = ((data.size ushr 16) and 0xFF).toByte()
        out[2] = ((data.size ushr 8) and 0xFF).toByte()
        out[3] = (data.size and 0xFF).toByte()
        typeBytes.copyInto(out, 4)
        data.copyInto(out, 8)
        out[8 + data.size] = ((crc ushr 24) and 0xFF).toByte()
        out[9 + data.size] = ((crc ushr 16) and 0xFF).toByte()
        out[10 + data.size] = ((crc ushr 8) and 0xFF).toByte()
        out[11 + data.size] = (crc and 0xFF).toByte()
        return out
    }

    private fun offsets(bytes: ByteArray): List<Triple<String, Int, Int>> {
        val list = mutableListOf<Triple<String, Int, Int>>()
        var offset = 8
        while (offset + 8 <= bytes.size) {
            val length = ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            val type = String(bytes, offset + 4, 4, StandardCharsets.US_ASCII)
            list += Triple(type, offset + 8, offset + 8 + length)
            offset += 12 + length
            if (type == "IEND") break
        }
        return list
    }

    private fun chunkTypes(bytes: ByteArray) = offsets(bytes).map { it.first }

    private fun tEXtChunks(bytes: ByteArray): Map<String, String> = offsets(bytes)
        .filter { it.first == "tEXt" }
        .associate { (_, start, end) ->
            var i = start
            while (i < end && bytes[i] != 0.toByte()) i++
            String(bytes, start, i - start) to String(bytes, i + 1, end - i - 1, StandardCharsets.US_ASCII)
        }
}
