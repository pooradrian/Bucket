package com.bucket.data.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

enum class TransferFormat { CCV1, CCV2, BUK, PERCHANCE, LOREBOOK, WORLDINFO }

data class CardImport(val character: ImportedCharacter, val format: TransferFormat, val png: ByteArray? = null)

object CharacterImport {
    fun isGzip(bytes: ByteArray): Boolean = bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(bytes)).use { zip ->
        val out = ByteArrayOutputStream()
        zip.copyTo(out)
        out.toByteArray()
    }

    fun detect(bytes: ByteArray, fileName: String): TransferFormat {
        if (fileName.endsWith(".buk")) return TransferFormat.BUK
        if (fileName.lowercase().endsWith(".txt")) return TransferFormat.LOREBOOK
        if (PngMeta.isPng(bytes)) return TransferFormat.CCV2
        val text = runCatching { String(if (isGzip(bytes)) gunzip(bytes) else bytes, Charsets.UTF_8) }.getOrNull()
            ?: throw IllegalArgumentException("Unrecognized file format")
        val json = runCatching { parseJson(text) as? JsonObject }.getOrNull()
            ?: throw IllegalArgumentException("Unrecognized file format")
        if (json.str("formatName") == "dexie" && json.obj("data")?.get("tables").jsTruthy()) return TransferFormat.PERCHANCE
        if (json["entries"] is JsonObject || json["entries"] is JsonArray) return TransferFormat.WORLDINFO
        if (json.str("spec")?.startsWith("chara_card_v") == true) return TransferFormat.CCV2
        if (json["name"].jsTruthy() || json["first_mes"].jsTruthy() || json["description"].jsTruthy()) return TransferFormat.CCV1
        throw IllegalArgumentException("Unrecognized file format")
    }

    fun read(bytes: ByteArray, format: TransferFormat): CardImport {
        if (format == TransferFormat.CCV2 && PngMeta.isPng(bytes)) {
            val metadata = PngMeta.readCharaMetadata(bytes)
            val character = if (metadata != null) {
                CharacterCardSchema.parseV2(parseJson(metadata) as JsonObject)
            } else {
                ImportedCharacter(name = "Unknown Character")
            }
            return CardImport(character, format, png = bytes)
        }
        val text = String(if (isGzip(bytes)) gunzip(bytes) else bytes, Charsets.UTF_8)
        val json = parseJson(text) as JsonObject
        val character = if (format == TransferFormat.CCV2) CharacterCardSchema.parseV2(json) else CharacterCardSchema.parseV1(json)
        return CardImport(character, format)
    }
}
