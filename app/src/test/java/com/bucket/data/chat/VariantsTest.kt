package com.bucket.data.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VariantsTest {
    private val enc: (String) -> String = { "E($it)" }
    private val dec: (String) -> String = { if (it.startsWith("E(")) it.removePrefix("E(").removeSuffix(")") else error("bad") }

    @Test fun codecKeepsOneXShapeAndOrder() {
        val raw = VariantCodec.encode(
            listOf(
                ReplyVariant("a", "hi", 10, characterId = "qc1", speakerName = "Nyx", thinkingMs = 400),
                ReplyVariant("b", "yo", 20),
            ),
            enc,
        )
        assertEquals(
            """[{"id":"a","content":"E(hi)","timestamp":10,"characterId":"qc1","speakerName":"Nyx","thinkingMs":400},""" +
                """{"id":"b","content":"E(yo)","timestamp":20}]""",
            raw,
        )
        assertEquals("", VariantCodec.encode(emptyList(), enc))
    }

    @Test fun decodeKeepsUnknownKeysAndUndecryptableCiphertext() {
        // 1.x writes timestamps as JS numbers; a corrupted entry must survive a rewrite untouched.
        val raw = """[{"id":"a","content":"E(x)","timestamp":1.7e12,"future":true},{"id":"b","content":"zz","timestamp":5,"thinkingMs":0}]"""
        val v = VariantCodec.decode(raw, dec)
        assertEquals("x", v[0].content)
        assertEquals(1_700_000_000_000, v[0].timestamp)
        assertEquals(JsonPrimitive(true), v[0].extra["future"])
        assertEquals("zz", v[1].cipher)
        assertNull(v[1].thinkingMs)
        val again = Json.parseToJsonElement(VariantCodec.encode(v, enc)).jsonArray
        assertEquals(JsonPrimitive("zz"), again[1].jsonObject["content"])
        assertEquals(JsonPrimitive(true), again[0].jsonObject["future"])
        assertEquals(emptyList<ReplyVariant>(), VariantCodec.decode("not json", dec))
    }

    private fun msg(content: String, ts: Long, vararg variants: ReplyVariant, characterId: String = "") =
        ChatMessage("m", "assistant", content, ts, characterId = characterId, variants = variants.toList())

    @Test fun deckIsTimestampOrderedWithLiveDerived() {
        val m = msg("live", 20, ReplyVariant("v3", "c", 30), ReplyVariant("v1", "a", 10))
        assertEquals(listOf("a", "live", "c"), VariantDeck.deck(m).map { it.content })
        assertEquals(1, VariantDeck.livePos(m))
        assertEquals(3, VariantDeck.size(m))
        // Ties keep array order with the live reply last.
        assertEquals(1, VariantDeck.livePos(msg("live", 10, ReplyVariant("v", "a", 10))))
    }

    @Test fun stepSwapsWithNeighbourAndKeepsOrderStable() {
        val m = msg("b", 20, ReplyVariant("v1", "a", 10), ReplyVariant("v3", "c", 30))
        val right = VariantDeck.step(m, 1, "n1")!!
        assertEquals("c", right.content)
        assertEquals(30, right.timestamp)
        assertEquals(listOf("a", "b", "c"), VariantDeck.deck(right).map { it.content })
        assertEquals(2, VariantDeck.livePos(right))
        val back = VariantDeck.step(right, -1, "n2")!!
        assertEquals("b", back.content)
        assertEquals(1, VariantDeck.livePos(back))
        assertNull(VariantDeck.step(VariantDeck.step(back, -1, "n3")!!, -1, "n4"))
    }

    @Test fun promotedVariantWithoutCharacterIdIsTheMainCharacter() {
        val m = msg("qc reply", 20, ReplyVariant("v1", "main reply", 10), characterId = "qc1")
        val switched = VariantDeck.step(m, -1, "n")!!
        assertEquals("", switched.characterId)
        assertEquals("qc1", switched.variants.single().characterId)
    }

    @Test fun deleteLivePromotesNeighbour() {
        val m = msg("b", 20, ReplyVariant("v1", "a", 10), ReplyVariant("v3", "c", 30))
        val d = VariantDeck.deleteLive(m)!!
        assertEquals("c", d.content)
        assertEquals(listOf("a"), d.variants.map { it.content })
        val last = VariantDeck.deleteLive(msg("c", 30, ReplyVariant("v1", "a", 10)))!!
        assertEquals("a", last.content)
        assertNull(VariantDeck.deleteLive(msg("only", 1)))
    }

    @Test fun forkFreshAndEditMoveToTheEnd() {
        val m = msg("a", 10, ReplyVariant("v0", "z", 5)).copy(thinkingMs = 300)
        val f = VariantDeck.fork(m, 99, "arch", "fork")!!
        assertEquals("a", f.content)
        assertEquals(99, f.timestamp)
        assertEquals(300L, f.thinkingMs)
        assertEquals(listOf("z", "a", "a"), VariantDeck.deck(f).map { it.content })
        val fr = VariantDeck.fresh(m, 99, "arch")!!
        assertEquals("", fr.content)
        assertNull(fr.thinkingMs)
        assertEquals(2, VariantDeck.livePos(fr))
        val e = VariantDeck.editLive(m, "new", 99)
        assertEquals(1, VariantDeck.livePos(e))
        assertNull(e.thinkingMs)
    }

    @Test fun forkAtCopiesChosenEntryToLiveAndArchivesOldLive() {
        val m = msg("live", 20, ReplyVariant("v1", "a", 10, characterId = "qc", speakerName = "N", thinkingMs = 500))
        val f = VariantDeck.forkAt(m, 0, 99, "arch", "fork")!!
        assertEquals("a", f.content)
        assertEquals(99, f.timestamp)
        assertEquals("qc", f.characterId)
        assertEquals("N", f.speakerName)
        assertEquals(500L, f.thinkingMs)
        assertEquals(listOf("a", "live", "a"), VariantDeck.deck(f).map { it.content })
        assertEquals(listOf("v1", "arch"), f.variants.map { it.id })

        val cipher = msg("a", 10, ReplyVariant("v", "", 20, cipher = "zz"))
        assertNull(VariantDeck.forkAt(cipher, 1, 99, "arch", "fork"))
    }

    @Test fun deleteAtAndEditAtModifyTargetSlot() {
        val m = msg("b", 20, ReplyVariant("v1", "a", 10), ReplyVariant("v3", "c", 30))
        val edited = VariantDeck.editAt(m, 0, "a2", 99)
        assertEquals(listOf("b", "c", "a2"), VariantDeck.deck(edited).map { it.content })
        assertEquals(0, VariantDeck.livePos(edited))

        val deletedVariant = VariantDeck.deleteAt(edited, 2)!!
        assertEquals(listOf("b", "c"), VariantDeck.deck(deletedVariant).map { it.content })

        val deletedLive = VariantDeck.deleteAt(deletedVariant, 0)!!
        assertEquals("c", deletedLive.content)
        assertNull(VariantDeck.deleteAt(deletedLive, 0))
    }

    @Test fun undecryptableEntriesAreNeverPromoted() {
        val m = msg("a", 10, ReplyVariant("v", "", 20, cipher = "zz"))
        assertNull(VariantDeck.step(m, 1, "n"))
        assertNull(VariantDeck.deleteLive(m))
        assertNull(VariantDeck.fork(m.copy(decryptFailed = true), 1, "a", "b"))
    }
}
