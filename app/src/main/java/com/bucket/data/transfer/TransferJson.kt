package com.bucket.data.transfer

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }
private val plainJson = Json { ignoreUnknownKeys = true }

internal fun pretty(json: JsonElement): String = prettyJson.encodeToString(JsonElement.serializer(), json)

internal fun newId(): String = UUID.randomUUID().toString()

internal fun parseJson(text: String): JsonElement = plainJson.parseToJsonElement(text)

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toLong()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

/** JS truthiness for the fields format detection reads. */
internal fun JsonElement?.jsTruthy(): Boolean = when (this) {
    null, is JsonNull -> false
    is JsonPrimitive -> if (isString) content.isNotEmpty() else content.isNotEmpty() && content != "false" && content != "0"
    else -> true
}

internal fun jsonString(el: JsonElement?, empty: String = ""): String =
    (el as? JsonPrimitive)?.takeIf { it.isString }?.content ?: empty

internal fun stringArray(el: JsonElement?): List<String> =
    (el as? JsonArray)?.mapNotNull { jsonString(it).takeIf { s -> s.isNotEmpty() } }.orEmpty()
