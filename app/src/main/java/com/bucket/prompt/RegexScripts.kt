package com.bucket.prompt

import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** SillyTavern placement numbers. */
enum class RegexPlacement(val value: Int) {
    MdDisplay(0),
    UserInput(1),
    AiOutput(2),
    WorldInfo(5),
    Reasoning(6),
    ;

    companion object {
        fun from(value: Int): RegexPlacement? = entries.firstOrNull { it.value == value }
    }
}

/** Which pass is running: the stored text, the display, or the outgoing prompt. */
enum class RegexMode { Source, Display, Prompt, PromptRender }

data class RegexScript(
    val id: String,
    val name: String,
    val find: String,
    val replace: String,
    val placements: Set<RegexPlacement> = setOf(RegexPlacement.AiOutput),
    val disabled: Boolean = false,
    val markdownOnly: Boolean = false,
    val promptOnly: Boolean = false,
    val runOnEdit: Boolean = false,
    val minDepth: Int? = null,
    val maxDepth: Int? = null,
    val trimStrings: List<String> = emptyList(),
)

object RegexEngine {
    /** Long replies skip regex entirely: Java's matcher cannot be interrupted, so this bounds a pathological pattern. */
    private const val MAX_TEXT = 200_000

    class CompileException(message: String) : Exception(message)

    class Compiled(val pattern: Pattern, val global: Boolean)

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Compiled>()

    fun compile(find: String): Compiled {
        cache[find]?.let { return it }
        if (find.isEmpty()) throw CompileException("Empty pattern")
        val literal = splitLiteral(find)
        val source = literal?.first ?: find
        val flags = literal?.second ?: ""
        var options = 0
        var global = false
        for (flag in flags) {
            when (flag) {
                'g' -> global = true
                'i' -> options = options or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
                'm' -> options = options or Pattern.MULTILINE
                's' -> options = options or Pattern.DOTALL
                'u', 'd' -> Unit
                'y' -> throw CompileException("Sticky (y) regex isn't supported")
                'v' -> throw CompileException("Unicode sets (v) aren't supported")
                else -> throw CompileException("Unknown regex flag: $flag")
            }
        }
        return try {
            Compiled(Pattern.compile(source, options), global).also {
                if (cache.size >= 64) cache.clear()
                cache[find] = it
            }
        } catch (e: PatternSyntaxException) {
            throw CompileException(e.description)
        }
    }

    fun compileError(find: String): String? = try {
        compile(find)
        null
    } catch (e: Exception) {
        e.message ?: "Invalid pattern"
    }

    fun apply(
        text: String,
        scripts: List<RegexScript>,
        placement: RegexPlacement,
        depth: Int = 0,
        mode: RegexMode = RegexMode.Source,
    ): String {
        if (text.isEmpty() || text.length > MAX_TEXT) return text
        var result = text
        for (script in scripts) {
            if (!script.matches(placement, depth, mode)) continue
            val compiled = try {
                compile(script.find)
            } catch (_: CompileException) {
                continue
            }
            result = try {
                applyOne(result, script, compiled)
            } catch (_: StackOverflowError) {
                result
            } catch (_: Exception) {
                result
            }
        }
        return result
    }

    private fun RegexScript.matches(placement: RegexPlacement, depth: Int, mode: RegexMode): Boolean {
        if (disabled || find.isEmpty() || placement !in placements) return false
        if (minDepth != null && depth < minDepth) return false
        if (maxDepth != null && depth > maxDepth) return false
        return when (mode) {
            RegexMode.Source -> !markdownOnly && !promptOnly
            RegexMode.Display -> markdownOnly && !promptOnly
            RegexMode.Prompt -> promptOnly
            RegexMode.PromptRender -> !markdownOnly
        }
    }

    private fun applyOne(text: String, script: RegexScript, compiled: Compiled): String {
        val matcher = compiled.pattern.matcher(text)
        val out = if (compiled.global) {
            val sb = StringBuilder()
            var last = 0
            while (matcher.find()) {
                sb.append(text, last, matcher.start())
                sb.append(expandReplacement(script.replace, matcher, text))
                last = matcher.end()
            }
            sb.append(text, last, text.length)
            sb.toString()
        } else {
            if (!matcher.find()) return trim(text, script)
            text.substring(0, matcher.start()) +
                expandReplacement(script.replace, matcher, text) +
                text.substring(matcher.end())
        }
        return trim(out, script)
    }

    private fun trim(text: String, script: RegexScript): String =
        script.trimStrings.fold(text) { acc, s -> if (s.isEmpty()) acc else acc.replace(s, "") }

    /** JS `String.replace` replacement syntax, plus SillyTavern's `{{match}}`. */
    internal fun expandReplacement(replace: String, matcher: Matcher, text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < replace.length) {
            val c = replace[i]
            if (c == '{' && replace.regionMatches(i, "{{match}}", 0, 9, ignoreCase = true)) {
                sb.append(matcher.group())
                i += 9
                continue
            }
            if (c != '$' || i == replace.length - 1) {
                sb.append(c)
                i++
                continue
            }
            when (val next = replace[i + 1]) {
                '$' -> {
                    sb.append('$')
                    i += 2
                }
                '&' -> {
                    sb.append(matcher.group())
                    i += 2
                }
                '`' -> {
                    sb.append(text, 0, matcher.start())
                    i += 2
                }
                '\'' -> {
                    sb.append(text, matcher.end(), text.length)
                    i += 2
                }
                '<' -> {
                    val close = replace.indexOf('>', i + 2)
                    if (close == -1) {
                        sb.append(c)
                        i++
                    } else {
                        val name = replace.substring(i + 2, close)
                        sb.append(runCatching { matcher.group(name) }.getOrNull().orEmpty())
                        i = close + 1
                    }
                }
                in '0'..'9' -> {
                    var end = i + 1
                    var num = 0
                    while (end < replace.length && end < i + 3 && replace[end].isDigit()) {
                        num = num * 10 + (replace[end] - '0')
                        end++
                    }
                    if (num == 0) {
                        sb.append(replace, i, end)
                        i = end
                    } else {
                        var group = if (num <= matcher.groupCount()) runCatching { matcher.group(num) }.getOrNull() else null
                        if (group == null && end - (i + 1) == 2) {
                            val one = replace[i + 1] - '0'
                            if (one in 1..matcher.groupCount()) {
                                group = runCatching { matcher.group(one) }.getOrNull()
                                end = i + 2
                            }
                        }
                        if (group != null) {
                            sb.append(group)
                            i = end
                        } else {
                            sb.append(replace, i, end)
                            i = end
                        }
                    }
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    /** `/source/flags`; a bare string is treated as the pattern. The last slash delimits, like JS literals. */
    private fun splitLiteral(find: String): Pair<String, String>? {
        if (!find.startsWith("/")) return null
        val last = find.lastIndexOf('/')
        if (last <= 0) return null
        return find.substring(1, last) to find.substring(last + 1)
    }
}

object RegexScripts {
    private val json = Json { ignoreUnknownKeys = true }
    private val prettyJson = Json { prettyPrint = true }

    fun parseList(raw: String?): List<RegexScript> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            (json.parseToJsonElement(raw) as? JsonArray)?.mapNotNull(::fromJson)
        }.getOrNull().orEmpty()
    }

    fun serializeList(scripts: List<RegexScript>): String =
        buildJsonArray { scripts.forEach { add(toJson(it)) } }.toString()

    fun serializeListPretty(scripts: List<RegexScript>): String =
        prettyJson.encodeToString(JsonArray.serializer(), JsonArray(scripts.map(::toJson)))

    /** Appends [incoming], giving a fresh id to anything that collides with [existing]. */
    fun merge(existing: List<RegexScript>, incoming: List<RegexScript>): List<RegexScript> {
        val ids = existing.mapTo(HashSet()) { it.id }
        return existing + incoming.map { script ->
            if (script.id.isNotEmpty() && ids.add(script.id)) {
                script
            } else {
                script.copy(id = java.util.UUID.randomUUID().toString()).also { ids.add(it.id) }
            }
        }
    }

    fun fromJson(el: JsonElement): RegexScript? {
        val o = el as? JsonObject ?: return null
        return RegexScript(
            id = PromptConfig.jsString(o["id"]),
            name = o.str("scriptName").orEmpty(),
            find = o.str("findRegex").orEmpty(),
            replace = o.str("replaceString").orEmpty(),
            placements = (o["placement"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull?.let(RegexPlacement::from) }
                ?.toSet()
                .orEmpty(),
            disabled = o.bool("disabled") ?: false,
            markdownOnly = o.bool("markdownOnly") ?: false,
            promptOnly = o.bool("promptOnly") ?: false,
            runOnEdit = o.bool("runOnEdit") ?: false,
            minDepth = (o["minDepth"] as? JsonPrimitive)?.intOrNull,
            maxDepth = (o["maxDepth"] as? JsonPrimitive)?.intOrNull,
            trimStrings = (o["trimStrings"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                .orEmpty(),
        )
    }

    fun toJson(s: RegexScript): JsonObject = buildJsonObject {
        put("id", s.id)
        put("scriptName", s.name)
        put("findRegex", s.find)
        put("replaceString", s.replace)
        put("placement", buildJsonArray { s.placements.map { it.value }.sorted().forEach { add(it) } })
        put("disabled", s.disabled)
        put("markdownOnly", s.markdownOnly)
        put("promptOnly", s.promptOnly)
        put("runOnEdit", s.runOnEdit)
        if (s.minDepth != null) put("minDepth", s.minDepth) else put("minDepth", JsonNull)
        if (s.maxDepth != null) put("maxDepth", s.maxDepth) else put("maxDepth", JsonNull)
        put("trimStrings", buildJsonArray { s.trimStrings.forEach { add(it) } })
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}
