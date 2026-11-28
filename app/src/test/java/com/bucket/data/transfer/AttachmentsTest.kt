package com.bucket.data.transfer

import com.bucket.chat.ChatTurn
import com.bucket.chat.Endpoint
import com.bucket.chat.EndpointConfig
import com.bucket.data.chat.ChatMessage
import com.bucket.data.crypto.FieldCrypto
import com.bucket.prompt.PromptEngine
import com.bucket.prompt.PromptMessage
import java.nio.file.Files
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalEncodingApi::class)
class AttachmentsTest {
    private val crypto = FieldCrypto(ByteArray(32) { it.toByte() })

    private fun store(): AttachmentStore {
        val dir = Files.createTempDirectory("att-test").toFile()
        return AttachmentStore(dir, crypto)
    }

    private fun b64(text: String) = Base64.encode(text.toByteArray(Charsets.UTF_8))

    @Test fun saveLoadAndDeleteAttachment() {
        val s = store()
        val raw = byteArrayOf(1, 2, 3, 4, 5)
        val att = s.save("audio", "voice.wav", "audio/wav", Base64.encode(raw), durationMs = 12_300)
        assertEquals(5L, att.size)
        assertEquals(12_300L, att.durationMs)
        assertArrayEquals(raw, s.loadBytes(att.id))
        assertEquals("[Sent a voice note]", s.label(listOf(att)))
        s.delete(listOf(att))
        assertNull(s.loadBytes(att.id))
    }

    @Test fun expandMessagesCapsLiveAttachmentsAndEndpointRedactsBody() {
        val s = store()
        val img = s.save("image", "pic.jpg", "image/jpeg", b64("IMGDATA"), null)
        val txt = s.save("file", "note.txt", "text/plain", b64("hello file"), null)
        val oldAtts = (1..5).map { i ->
            val a = s.save("image", "p$i.jpg", "image/jpeg", b64("D$i"), null)
            ChatTurn("user", "turn $i", listOf(a))
        }

        val expanded = s.expandMessages(oldAtts)
        val firstContent = expanded.api[0].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(firstContent.contains("[Earlier attachments omitted: p1.jpg]"))
        val latestApiParts = expanded.api[4].jsonObject["content"]!!.jsonArray
        assertTrue(latestApiParts[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content.startsWith("data:image/jpeg;base64,"))
        val latestDispParts = expanded.display[4].jsonObject["content"]!!.jsonArray
        assertEquals("[image p5.jpg, 2 B]", latestDispParts[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content)

        val endpoint = Endpoint(s)
        val built = endpoint.buildRequest(
            listOf(ChatTurn("user", "look", listOf(img, txt))),
            EndpointConfig("http://h:1", model = "m"),
        )
        val wireStr = built.wireBody.toString()
        val bodyStr = built.body.toString()
        assertTrue(wireStr.contains("data:image/jpeg;base64,"))
        assertTrue(wireStr.contains("hello file"))
        assertFalse(bodyStr.contains("IMGDATA"))
        assertFalse(bodyStr.contains("hello file"))
        assertTrue(bodyStr.contains("[image pic.jpg"))
        assertTrue(bodyStr.contains("[File: note.txt"))
    }

    @Test fun digestMessagesInlinesTextAndLimitsMedia() {
        val s = store()
        val txt = s.save("file", "long.txt", "text/plain", b64("a".repeat(3100)), null)
        val media = (1..5).map { i -> s.save("image", "m$i.png", "image/png", b64("P$i"), null) }
        val messages = media.mapIndexed { idx, m ->
            ChatMessage("id$idx", "user", s.label(listOf(m)), idx.toLong(), attachments = listOf(m))
        } + ChatMessage("txt", "user", "read this", 99L, attachments = listOf(txt))

        val digested = s.digestMessages(messages)
        assertEquals(4, digested.media.size)
        assertEquals(listOf("m2.png", "m3.png", "m4.png", "m5.png"), digested.media.map { it.name })
        assertTrue(digested.messages[0].content.contains("[Attached image: m1.png (not shown)]"))
        assertEquals("[Attached image: m2.png]", digested.messages[1].content)
        assertTrue(digested.messages.last().content.contains("[Attached file long.txt]\n" + "a".repeat(3000) + "\n[truncated]"))
    }

    @Test fun runWithMediaFallsBackOnErrorButPropagatesCancellation() = runBlocking {
        val att = Attachment("1", "image", "a.jpg", "image/jpeg", 10)
        val fallback = AttachmentStore.runWithMedia(listOf(att)) { m ->
            if (m.isNotEmpty()) error("unsupported")
            "ok-text-only"
        }
        assertEquals("ok-text-only", fallback)

        var cancelled = false
        try {
            AttachmentStore.runWithMedia(listOf(att)) { throw CancellationException("stop") }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test fun withLatestAttachmentsAttachesDraftToLastUserTurn() {
        val att = Attachment("1", "image", "a.jpg", "image/jpeg", 10)
        val full = listOf(
            PromptMessage("2", "assistant", "hello"),
            PromptMessage("1", "user", "hi", attachments = listOf(att)),
        )
        val turns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "hi"),
        )
        val out = PromptEngine.withLatestAttachments(turns, full, "hi")
        assertNotNull(out.last().attachments.singleOrNull())
        assertEquals("1", out.last().attachments.single().id)
    }
}
