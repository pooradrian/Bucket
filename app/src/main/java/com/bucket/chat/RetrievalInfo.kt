package com.bucket.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.roundToLong

data class RetrievalInfo(val ms: Long, val results: List<String>)

fun formatRagDuration(ms: Long): String =
    if (ms < 1000) "$ms ms" else String.format(java.util.Locale.US, "%.1f s", ms / 1000.0)

/** `parseRagInfo`: only a numeric `ms` and an array of non-blank strings count. */
fun parseRetrievalInfo(requestInfo: String): RetrievalInfo? {
    if (requestInfo.isEmpty() || !requestInfo.contains("\"rag\"")) return null
    val rag = runCatching {
        (Json.parseToJsonElement(requestInfo) as? JsonObject)?.get("rag") as? JsonObject
    }.getOrNull() ?: return null
    val ms = (rag["ms"] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toDoubleOrNull() ?: return null
    val results = (rag["results"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { it.isNotBlank() } }
        ?: return null
    return RetrievalInfo(ms.roundToLong(), results)
}
