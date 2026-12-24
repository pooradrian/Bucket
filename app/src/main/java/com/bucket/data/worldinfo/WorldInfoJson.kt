package com.bucket.data.worldinfo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object WorldInfoJson {
    private val json = Json { ignoreUnknownKeys = true }
    private val pretty = Json { prettyPrint = true }

    private val KNOWN_KEYS = setOf(
        "uid", "key", "keysecondary", "comment", "content", "constant", "disable", "selective",
        "selectiveLogic", "order", "position", "depth", "role", "probability", "useProbability",
        "caseSensitive", "matchWholeWords", "scanDepth", "group", "groupOverride", "groupWeight",
        "useGroupScoring", "excludeRecursion", "preventRecursion", "delayUntilRecursion", "sticky",
        "cooldown", "delay", "displayIndex", "addMemo", "outletName",
    )

    fun parse(text: String, fileName: String = "", allowEmpty: Boolean = false): WorldBook {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: throw IllegalArgumentException("Not a valid SillyTavern world info JSON file")
        val name = root.strOrNull("name")?.trim().orEmpty().ifEmpty { nameFromFile(fileName) }
        val rawEntries = parseEntryList(root["entries"])
        if (rawEntries.isEmpty() && !allowEmpty) throw IllegalArgumentException("No entries found in this file")
        val sorted = rawEntries.sortedWith(compareBy({ it.displayIndex ?: Int.MAX_VALUE }, { it.rawUid }, { it.index }))
        val used = HashSet<Int>()
        var nextUid = sorted.mapNotNull { it.rawUid }.filter { it >= 0 }.maxOrNull()?.plus(1) ?: 0
        val entries = sorted.map { raw ->
            val uid = raw.rawUid?.takeIf { it >= 0 && used.add(it) } ?: run {
                while (!used.add(nextUid)) nextUid++
                nextUid++
            }
            raw.entry.copy(uid = uid)
        }
        return WorldBook(id = "", name = name, entries = entries)
    }

    fun parseCharacterBook(obj: JsonObject, defaultName: String = ""): WorldBook? {
        val rawEntries = obj["entries"] as? JsonArray ?: return null
        val parsed = mutableListOf<RawEntry>()
        rawEntries.forEachIndexed { index, value ->
            val o = value as? JsonObject ?: return@forEachIndexed
            val ext = o["extensions"] as? JsonObject ?: JsonObject(emptyMap())
            val keys = keyList(o["keys"] ?: o["key"])
            val secondary = keyList(o["secondary_keys"] ?: o["keysecondary"])
            val enabled = o.bool("enabled")
            val displayIndex = ext.int("display_index") ?: o.int("displayIndex") ?: index
            val entry = WorldEntry(
                uid = o.int("uid") ?: o.int("id") ?: index,
                comment = o.strOrNull("comment") ?: o.strOrNull("name") ?: "",
                content = o.str("content"),
                keys = keys,
                secondaryKeys = secondary,
                constant = o.bool("constant") ?: false,
                disabled = if (enabled != null) !enabled else o.bool("disable") ?: false,
                selective = o.bool("selective") ?: secondary.isNotEmpty(),
                selectiveLogic = SelectiveLogic.from(ext.int("selectiveLogic") ?: o.int("selectiveLogic") ?: 0),
                order = o.int("insertion_order") ?: o.int("order") ?: ext.int("insertion_order") ?: ext.int("order") ?: 100,
                position = positionOf(o["position"]) ?: positionOf(ext["position"]) ?: WorldPosition.BeforeChar,
                depth = ext.int("depth") ?: o.int("depth") ?: 4,
                role = WorldRole.from(ext.int("role") ?: o.int("role") ?: 0),
                probability = ext.int("probability") ?: o.int("probability") ?: 100,
                useProbability = ext.bool("useProbability") ?: o.bool("useProbability") ?: true,
                caseSensitive = ext.bool("case_sensitive") ?: o.bool("case_sensitive") ?: o.bool("caseSensitive"),
                matchWholeWords = ext.bool("match_whole_words") ?: o.bool("matchWholeWords"),
                scanDepth = ext.int("scan_depth") ?: o.int("scanDepth"),
                group = ext.str("group").ifEmpty { o.str("group") },
                groupOverride = ext.bool("group_override") ?: o.bool("groupOverride") ?: false,
                groupWeight = ext.int("group_weight") ?: o.int("groupWeight") ?: 100,
                useGroupScoring = ext.bool("use_group_scoring") ?: o.bool("useGroupScoring"),
                excludeRecursion = ext.bool("exclude_recursion") ?: o.bool("excludeRecursion") ?: false,
                preventRecursion = ext.bool("prevent_recursion") ?: o.bool("preventRecursion") ?: false,
                delayUntilRecursion = delayLevel(ext["delay_until_recursion"] ?: o["delayUntilRecursion"]),
                sticky = ext.int("sticky") ?: o.int("sticky") ?: 0,
                cooldown = ext.int("cooldown") ?: o.int("cooldown") ?: 0,
                delay = ext.int("delay") ?: o.int("delay") ?: 0,
                displayIndex = displayIndex,
                outletName = ext.strOrNull("outlet_name") ?: o.strOrNull("outletName") ?: "",
            )
            parsed += RawEntry(entry, entry.uid, displayIndex, index)
        }
        if (parsed.isEmpty()) return null
        val sorted = parsed.sortedWith(compareBy({ it.displayIndex ?: Int.MAX_VALUE }, { it.rawUid }, { it.index }))
        val used = HashSet<Int>()
        var nextUid = (sorted.maxOfOrNull { it.entry.uid } ?: -1) + 1
        val entries = sorted.map { raw ->
            val rawUid = raw.rawUid ?: -1
            val uid = rawUid.takeIf { it >= 0 && used.add(it) } ?: run {
                while (!used.add(nextUid)) nextUid++
                nextUid++
            }
            raw.entry.copy(uid = uid)
        }
        val name = obj.strOrNull("name")?.trim().orEmpty().ifEmpty { defaultName.trim().ifEmpty { "World Info" } }
        return WorldBook(id = "", name = name, entries = entries)
    }

    fun serialize(book: WorldBook): String = pretty.encodeToString(JsonObject.serializer(), bookToJson(book))

    fun bookToJson(book: WorldBook): JsonObject = buildJsonObject {
        put("name", book.name)
        put("entries", JsonObject(book.entries.associate { it.uid.toString() to entryToJson(it) }))
    }

    fun entryToJson(entry: WorldEntry): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        out["uid"] = JsonPrimitive(entry.uid)
        out["key"] = JsonArray(entry.keys.map(::JsonPrimitive))
        out["keysecondary"] = JsonArray(entry.secondaryKeys.map(::JsonPrimitive))
        out["comment"] = JsonPrimitive(entry.comment)
        out["content"] = JsonPrimitive(entry.content)
        out["constant"] = JsonPrimitive(entry.constant)
        out["disable"] = JsonPrimitive(entry.disabled)
        out["selective"] = JsonPrimitive(entry.selective)
        out["selectiveLogic"] = JsonPrimitive(entry.selectiveLogic.st)
        out["order"] = JsonPrimitive(entry.order)
        out["position"] = JsonPrimitive(entry.position.st)
        out["depth"] = JsonPrimitive(entry.depth)
        out["role"] = JsonPrimitive(entry.role.st)
        out["probability"] = JsonPrimitive(entry.probability)
        out["useProbability"] = JsonPrimitive(entry.useProbability)
        out["caseSensitive"] = entry.caseSensitive?.let(::JsonPrimitive) ?: JsonNull
        out["matchWholeWords"] = entry.matchWholeWords?.let(::JsonPrimitive) ?: JsonNull
        out["scanDepth"] = entry.scanDepth?.let(::JsonPrimitive) ?: JsonNull
        out["group"] = JsonPrimitive(entry.group)
        out["groupOverride"] = JsonPrimitive(entry.groupOverride)
        out["groupWeight"] = JsonPrimitive(entry.groupWeight)
        out["useGroupScoring"] = entry.useGroupScoring?.let(::JsonPrimitive) ?: JsonNull
        out["excludeRecursion"] = JsonPrimitive(entry.excludeRecursion)
        out["preventRecursion"] = JsonPrimitive(entry.preventRecursion)
        out["delayUntilRecursion"] = JsonPrimitive(entry.delayUntilRecursion)
        out["sticky"] = JsonPrimitive(entry.sticky)
        out["cooldown"] = JsonPrimitive(entry.cooldown)
        out["delay"] = JsonPrimitive(entry.delay)
        out["displayIndex"] = JsonPrimitive(entry.displayIndex)
        out["addMemo"] = JsonPrimitive(entry.addMemo)
        out["outletName"] = JsonPrimitive(entry.outletName)
        entry.extra.forEach { (k, v) -> if (k !in KNOWN_KEYS) out[k] = v }
        return JsonObject(out)
    }

    fun entryFromJson(el: JsonElement): WorldEntry? {
        val o = el as? JsonObject ?: return null
        val extra = JsonObject(o.filterKeys { it !in KNOWN_KEYS })
        val extensions = o["extensions"] as? JsonObject
        val legacyOutlet = extensions?.strOrNull("outlet_name")
        return WorldEntry(
            uid = o.int("uid") ?: 0,
            comment = o.strOrNull("comment") ?: o.strOrNull("memo") ?: o.strOrNull("title") ?: "",
            content = o.str("content"),
            keys = keyList(o["key"]),
            secondaryKeys = keyList(o["keysecondary"]),
            constant = o.bool("constant") ?: false,
            disabled = o.bool("disable") ?: false,
            selective = o.bool("selective") ?: true,
            selectiveLogic = SelectiveLogic.from(o.int("selectiveLogic") ?: 0),
            order = o.int("order") ?: 100,
            position = WorldPosition.from(o.int("position") ?: 0),
            depth = o.int("depth") ?: 4,
            role = WorldRole.from(o.int("role") ?: 0),
            probability = o.int("probability") ?: 100,
            useProbability = o.bool("useProbability") ?: true,
            caseSensitive = o.bool("caseSensitive"),
            matchWholeWords = o.bool("matchWholeWords"),
            scanDepth = o.int("scanDepth"),
            group = o.str("group"),
            groupOverride = o.bool("groupOverride") ?: false,
            groupWeight = o.int("groupWeight") ?: 100,
            useGroupScoring = o.bool("useGroupScoring"),
            excludeRecursion = o.bool("excludeRecursion") ?: false,
            preventRecursion = o.bool("preventRecursion") ?: false,
            delayUntilRecursion = delayLevel(o["delayUntilRecursion"]),
            sticky = o.int("sticky") ?: 0,
            cooldown = o.int("cooldown") ?: 0,
            delay = o.int("delay") ?: 0,
            displayIndex = o.int("displayIndex") ?: 0,
            addMemo = o.bool("addMemo") ?: true,
            outletName = o.strOrNull("outletName")?.takeIf { it.isNotEmpty() } ?: legacyOutlet.orEmpty(),
            extra = extra,
        )
    }

    private data class RawEntry(
        val entry: WorldEntry,
        val rawUid: Int?,
        val displayIndex: Int?,
        val index: Int,
    )

    private fun parseEntryList(el: JsonElement?): List<RawEntry> {
        val out = mutableListOf<RawEntry>()
        when (el) {
            is JsonObject -> el.forEach { (key, value) ->
                val obj = value as? JsonObject ?: return@forEach
                val rawUid = obj.int("uid") ?: key.trim().toIntOrNull()
                val entry = entryFromJson(obj) ?: return@forEach
                out += RawEntry(entry, rawUid, obj.int("displayIndex"), out.size)
            }
            is JsonArray -> el.forEachIndexed { index, value ->
                val obj = value as? JsonObject ?: return@forEachIndexed
                val rawUid = obj.int("uid") ?: index
                val entry = entryFromJson(obj) ?: return@forEachIndexed
                out += RawEntry(entry, rawUid, obj.int("displayIndex"), index)
            }
            else -> Unit
        }
        return out
    }

    private fun nameFromFile(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val stripped = Regex("(?i)\\.json$").replace(base, "")
        return stripped.trim().ifEmpty { "World Info" }
    }

    private fun positionOf(el: JsonElement?): WorldPosition? {
        val p = el as? JsonPrimitive ?: return null
        return when (p.content.trim().lowercase()) {
            "before_char", "before", "beforechar" -> WorldPosition.BeforeChar
            "after_char", "after", "afterchar" -> WorldPosition.AfterChar
            else -> intOf(p)?.let(WorldPosition::from)
        }
    }

    private fun delayLevel(el: JsonElement?): Int {
        val p = el as? JsonPrimitive ?: return 0
        p.booleanOrNull?.let { return if (it) 1 else 0 }
        val n = p.content.trim().toIntOrNull() ?: p.content.trim().toDoubleOrNull()?.toInt() ?: 0
        return n.coerceAtLeast(0)
    }

    private fun keyList(el: JsonElement?): List<String> = when (el) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }.filter { it.isNotEmpty() }
        is JsonPrimitive -> if (el.isString) el.content.split(',').map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
        else -> emptyList()
    }

    private fun JsonObject.str(key: String): String = strOrNull(key).orEmpty()

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let(::intOf)

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.let(::boolOf)

    private fun intOf(p: JsonPrimitive): Int? {
        val raw = p.content.trim()
        return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }

    private fun boolOf(p: JsonPrimitive): Boolean? {
        p.booleanOrNull?.let { return it }
        return when (p.content.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> p.content.trim().toIntOrNull()?.let { it != 0 }
                ?: p.content.trim().toDoubleOrNull()?.let { it != 0.0 }
        }
    }
}
