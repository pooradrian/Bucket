package com.bucket.data.transfer

import com.bucket.data.crypto.FieldCrypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalEncodingApi::class)
class BucketTransferTest {
    private val key = ByteArray(32) { it.toByte() }
    private val crypto = FieldCrypto(key)

    @Test fun zipRoundTrip() {
        val dir = Files.createTempDirectory("bucket-zip").toFile()
        val file = File(dir, "test.buk")
        val bytes = ByteArray(300) { (it % 251).toByte() }
        BucketZip.Writer(file).use { zip ->
            zip.addText("Bucket/settings.json", "{\"a\":\"猫\"}")
            zip.add("attachments/abc", bytes)
        }
        val entries = BucketZip.read(file.readBytes())
        assertEquals(setOf("Bucket/settings.json", "attachments/abc"), entries.keys)
        assertEquals("{\"a\":\"猫\"}", entries.getValue("Bucket/settings.json").toString(Charsets.UTF_8))
        assertArrayEquals(bytes, entries.getValue("attachments/abc"))
    }

    @Test fun zipDuplicateNamesGetSuffixed() {
        val dir = Files.createTempDirectory("bucket-zip").toFile()
        val file = File(dir, "dupes.zip")
        BucketZip.Writer(file).use { zip ->
            zip.addText("characters/Mira.json", "one")
            zip.addText("characters/Mira.json", "two")
            zip.addText("attachments/none", "three")
            zip.addText("attachments/none", "four")
        }
        val entries = BucketZip.read(file.readBytes())
        assertEquals("one", entries["characters/Mira.json"]!!.toString(Charsets.UTF_8))
        assertEquals("two", entries["characters/Mira (2).json"]!!.toString(Charsets.UTF_8))
        assertEquals("three", entries["attachments/none"]!!.toString(Charsets.UTF_8))
        assertEquals("four", entries["attachments/none (2)"]!!.toString(Charsets.UTF_8))
    }

    @Test fun zipNamesHandleNestedPaths() {
        assertEquals("id.json", BucketZip.entryName("chats/id.json"))
        assertEquals("id", BucketZip.baseNameWithoutExtension("characters/id.json"))
        assertEquals("json", BucketZip.extension("characters/id.JSON"))
        assertEquals("png", BucketZip.extension("characters/noext"))
        assertEquals("a.b", BucketZip.baseNameWithoutExtension("quickcharacters/a.b.json"))
    }

    @Test fun detectsFormats() {
        assertEquals(TransferFormat.BUK, CharacterImport.detect(ByteArray(0), "backup.buk"))
        assertEquals(TransferFormat.LOREBOOK, CharacterImport.detect(ByteArray(0), "Lore.txt"))
        assertEquals(TransferFormat.CCV2, CharacterImport.detect(png(), "card.png"))
        assertEquals(TransferFormat.CCV2, CharacterImport.detect("""{"spec":"chara_card_v2","data":{}}""".toByteArray(), "card.json"))
        assertEquals(TransferFormat.CCV1, CharacterImport.detect("""{"name":"Mira"}""".toByteArray(), "card.json"))
        assertEquals(
            TransferFormat.CCV2,
            CharacterImport.detect("""{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"Kai"}}""".toByteArray(), "card.json"),
        )
        assertEquals(TransferFormat.CCV1, CharacterImport.detect(gzip("""{"first_mes":"hi"}"""), "card.json.gz"))
        assertEquals(
            TransferFormat.PERCHANCE,
            CharacterImport.detect("""{"formatName":"dexie","data":{"tables":[]}}""".toByteArray(), "export.json"),
        )
        assertEquals(
            TransferFormat.WORLDINFO,
            CharacterImport.detect("""{"name":"Lore","entries":{"0":{"uid":0,"key":["a"],"content":"b"}}}""".toByteArray(), "lore.json"),
        )
        assertEquals(TransferFormat.WORLDINFO, CharacterImport.detect("""{"entries":[]}""".toByteArray(), "lore.json"))
    }

    @Test fun rejectsUnknownFormat() {
        try {
            CharacterImport.detect("hello".toByteArray(), "notes.json")
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun readsV1JsonAndV2Png() {
        val v1 = CharacterImport.read("""{"name":"Mira","first_mes":"hi"}""".toByteArray(), TransferFormat.CCV1)
        assertEquals("Mira", v1.character.name)
        assertEquals("hi", v1.character.initialMessage)
        assertNull(v1.png)

        val card = """{"spec":"chara_card_v2","data":{"name":"Kai","first_mes":"yo"}}"""
        val png = PngMeta.writeCharaMetadata(png(), card)
        val v2 = CharacterImport.read(png, TransferFormat.CCV2)
        assertEquals("Kai", v2.character.name)
        assertEquals("yo", v2.character.initialMessage)
        assertArrayEquals(png, v2.png)
    }

    @Test fun readsGzippedJsonCard() {
        val bytes = gzip("""{"name":"Mira","first_mes":"hi"}""")
        assertEquals(TransferFormat.CCV1, CharacterImport.detect(bytes, "card.json.gz"))
        val card = CharacterImport.read(bytes, TransferFormat.CCV1)
        assertEquals("Mira", card.character.name)
        assertEquals("hi", card.character.initialMessage)
    }

    @Test fun pngWithoutMetadataStillImports() {
        val card = CharacterImport.read(png(), TransferFormat.CCV2)
        assertEquals("Unknown Character", card.character.name)
        assertNotNull(card.png)
    }

    @Test fun attachmentStoreRoundTrip() {
        val files = Files.createTempDirectory("bucket-files").toFile()
        val store = AttachmentStore(files, crypto)
        val payload = "hello 猫".toByteArray()
        val base64 = Base64.encode(payload)
        val att = store.save("image", "cat.png", "image/png", base64, null)
        assertEquals(base64, store.loadBase64(att.id))
        assertTrue(File(files, "attachments/${att.id}").isFile)

        val list = listOf(att, att.copy(id = "second", kind = "audio", durationMs = 1200))
        val encoded = store.encode(list)
        assertTrue(encoded.contains("\"durationMs\":1200"))
        assertEquals(list, store.decode(encoded))
        assertEquals("[Sent 1 image, a voice note]", store.label(list))
    }

    @Test fun attachmentStoreRejectsOversize() {
        val files = Files.createTempDirectory("bucket-files").toFile()
        val store = AttachmentStore(files, crypto)
        val huge = "A".repeat((AttachmentStore.MAX_BYTES * 4 / 3 + 8).toInt())
        try {
            store.save("file", "big.bin", "application/octet-stream", huge, null)
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun attachmentDecodeSkipsUnknownKinds() {
        val files = Files.createTempDirectory("bucket-files").toFile()
        val store = AttachmentStore(files, crypto)
        val decoded = store.decode(
            parseJson(
                """[{"id":"a","kind":"image","name":"x","mime":"","size":1},
                    {"id":"b","kind":"weird","name":"y","mime":"","size":1},
                    {"kind":"image","name":"z"}]""",
            ) as kotlinx.serialization.json.JsonArray,
        )
        assertEquals(listOf("a"), decoded.map { it.id })
    }

    @Test fun attachmentLabels() {
        val files = Files.createTempDirectory("bucket-files").toFile()
        val store = AttachmentStore(files, crypto)
        fun att(kind: String) = Attachment("id-$kind", kind, "n", "", 1)
        assertEquals("[Sent 1 image]", store.label(listOf(att("image"))))
        assertEquals("[Sent 2 files]", store.label(listOf(att("file"), att("file"))))
    }

    @Test fun parsesLorebookLines() {
        assertEquals(listOf("a", "b"), TransferRepository.parseLorebook("\n a \n\n b \n"))
        assertTrue(TransferRepository.parseLorebook("  \n").isEmpty())
    }

    @Test fun lorebookNames() {
        assertEquals("Facts", TransferRepository.lorebookDisplayName("Facts.txt"))
        assertEquals("Facts", TransferRepository.lorebookDisplayName("Facts"))
        assertEquals("Facts.txt", TransferRepository.lorebookExportName("Facts"))
        assertEquals("Facts.TXT", TransferRepository.lorebookExportName("Facts.TXT"))
    }

    @Test fun settingsMergeKeepsUnknownKeysAndPrefersImported() {
        val current = parseJson("""{"a":1,"b":2,"old":"keep"}""") as JsonObject
        val imported = parseJson("""{"b":3,"c":4}""") as JsonObject
        val merged = TransferRepository.mergeSettings(current, imported)
        assertEquals(JsonPrimitive(1), merged["a"])
        assertEquals(JsonPrimitive(3), merged["b"])
        assertEquals(JsonPrimitive(4), merged["c"])
        assertEquals(JsonPrimitive("keep"), merged["old"])
    }

    @Test fun promptMergeDropsCredentials() {
        val current = parseJson("""{"prefix":"x","apiUrl":"http://keep","apiKey":"key"}""") as JsonObject
        val imported = parseJson("""{"prefix":"y","model":"m","apiUrl":"http://evil","apiKey":"leak"}""") as JsonObject
        val merged = TransferRepository.mergePrompt(current, imported)
        assertEquals(JsonPrimitive("y"), merged["prefix"])
        assertEquals(JsonPrimitive("m"), merged["model"])
        assertFalse(merged.containsKey("apiUrl"))
        assertFalse(merged.containsKey("apiKey"))
    }

    @Test fun customFieldsParserToleratesGarbage() {
        assertTrue(TransferRepository.parseCustomFields("").isEmpty())
        assertTrue(TransferRepository.parseCustomFields("not json").isEmpty())
        assertEquals(1, TransferRepository.parseCustomFields("""[{"id":"writingStyle","value":"x"}]""").size)
    }

    @Test fun readsJszipArchiveFrom1x() {
        val bytes = javaClass.getResourceAsStream("/transfer/legacy.buk")!!.use { it.readBytes() }
        val zip = BucketZip.read(bytes)
        assertEquals(
            setOf(
                "Bucket/settings.json", "Bucket/prompt.json", "characters/c1.json", "characters/c2.json",
                "lorebooks/Facts.txt", "folders/f1.json", "groups/g1.json", "chats/s1.json",
                "attachments/att1", "memories.json", "quickcharacters/c1.json", "qcicons/qc2.png", "icons/c1.png",
            ),
            zip.keys,
        )

        val card = CharacterCardSchema.parseV2(parseJson(zip.getValue("characters/c1.json").toString(Charsets.UTF_8)) as JsonObject)
        assertEquals("Élodie 猫", card.name)
        assertEquals("hello 猫", card.initialMessage)
        assertEquals(listOf("lb1"), card.lorebookIds)
        assertEquals("terse", card.writingStyle())
        assertEquals("p1", card.personaId)

        val lorebook = parseJson(zip.getValue("lorebooks/Facts.txt").toString(Charsets.UTF_8)) as JsonObject
        assertEquals(
            listOf("fact one", "fact two 猫"),
            lorebook.arr("entries")!!.map { (it as JsonObject).str("text") },
        )

        val session = parseJson(zip.getValue("chats/s1.json").toString(Charsets.UTF_8)) as JsonObject
        assertEquals("c1", session.str("characterId"))
        val assistant = (session.arr("messages")!![1] as JsonObject)
        assertEquals("yo", assistant.str("content"))
        val variant = (assistant.arr("variants")!![0] as JsonObject)
        assertEquals("yo v1", variant.str("content"))
        assertEquals("v1", variant.str("id"))
        assertEquals(
            listOf("att1"),
            assistant.arr("attachments")!!.map { (it as JsonObject).str("id") },
        )

        val settings = parseJson(zip.getValue("Bucket/settings.json").toString(Charsets.UTF_8)) as JsonObject
        assertEquals("#111111", settings.str("bgPrimary"))    }

    @Test fun gzipHelpers() {
        assertTrue(CharacterImport.isGzip(gzip("{}")))
        assertFalse(CharacterImport.isGzip("{}".toByteArray()))
        assertEquals("{}", CharacterImport.gunzip(gzip("{}")).toString(Charsets.UTF_8))
    }

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray()) }
        return out.toByteArray()
    }

    private fun png(): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + chunk("IEND", ByteArray(0))

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = java.util.zip.CRC32().apply {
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
}
