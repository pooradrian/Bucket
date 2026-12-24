package com.bucket.prompt

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

data class MacroInfo(val key: String, val description: String)

class MacroContext(
    val charName: String = "",
    val userName: String = "User",
    val personaName: String = "",
    val charDescription: String = "",
    val charPersonality: String = "",
    val charScenario: String = "",
    val charExamples: String = "",
    val chatId: String = "",
    val turn: Int = 0,
    val messages: List<PromptMessage> = emptyList(),
    val groups: List<String> = emptyList(),
    val vars: MutableMap<String, String> = LinkedHashMap(),
    val globalVars: MutableMap<String, String> = LinkedHashMap(),
    val outlets: Map<String, String> = emptyMap(),
    val original: String? = null,
    val random: Random = Random.Default,
    val clock: () -> Long = { System.currentTimeMillis() },
    val timeZone: TimeZone = TimeZone.getDefault(),
    val locale: Locale = Locale.getDefault(),
) {
    fun withOutlets(map: Map<String, String>): MacroContext {
        if (map.isEmpty() || map == outlets) return this
        val merged = LinkedHashMap<String, String>()
        merged.putAll(outlets)
        merged.putAll(map)
        return MacroContext(
            charName, userName, personaName, charDescription, charPersonality, charScenario, charExamples,
            chatId, turn, messages, groups, vars, globalVars, merged, original, random, clock, timeZone, locale,
        )
    }

    fun copyForReadonly(): MacroContext = MacroContext(
        charName, userName, personaName, charDescription, charPersonality, charScenario, charExamples,
        chatId, turn, messages, groups,
        LinkedHashMap(vars), LinkedHashMap(globalVars), outlets, original,
        Random(0), clock, timeZone, locale,
    )
}

object MacroEngine {
    const val CHAR = "char"
    const val USER = "user"

    val MACROS: List<MacroInfo> = listOf(
        MacroInfo("{{char}}", "Character name"),
        MacroInfo("{{user}}", "Active persona / user name"),
        MacroInfo("{{persona}}", "Active persona name"),
        MacroInfo("{{description}}", "Character description"),
        MacroInfo("{{personality}}", "Character personality"),
        MacroInfo("{{scenario}}", "Character scenario"),
        MacroInfo("{{examples}}", "Character example messages"),
        MacroInfo("{{group}}", "Group member names, comma separated"),
        MacroInfo("{{date}} / {{date::format}}", "Current date (default yyyy-MM-dd)"),
        MacroInfo("{{time}} / {{time::format}}", "Current time (default HH:mm)"),
        MacroInfo("{{datetime}} / {{datetime::format}}", "Current date and time (default yyyy-MM-dd HH:mm)"),
        MacroInfo("{{isodate}} / {{isotime}}", "ISO date (yyyy-MM-dd) / ISO time (HH:mm)"),
        MacroInfo("{{weekday}}", "Current weekday name"),
        MacroInfo("{{lastMessage}}", "Last visible chat message"),
        MacroInfo("{{lastUserMessage}} / {{lastCharMessage}}", "Last user / character message"),
        MacroInfo("{{lastMessageId}}", "Id of the last visible message"),
        MacroInfo("{{messageCount}}", "Number of visible messages"),
        MacroInfo("{{chatId}} / {{turn}}", "Current chat id / completed reply count"),
        MacroInfo("{{random::a::b}} or {{random:a,b}}", "Pick one option at random"),
        MacroInfo("{{pick::a::b}} or {{pick:a,b}}", "Pick one option consistently for this turn"),
        MacroInfo("{{roll:1d6}} / {{roll::2d6+1}}", "Roll dice"),
        MacroInfo("{{setvar::name::value}} / {{getvar::name}}", "Set or read a variable for this chat"),
        MacroInfo("{{addvar::name::value}} / {{incvar::name}} / {{decvar::name}}", "Modify a chat variable"),
        MacroInfo("{{setglobalvar::name::value}} / {{getglobalvar::name}}", "Set or read a global variable"),
        MacroInfo("{{newline}} / {{trim}} / {{noop}}", "Insert newline / trim surrounding newlines / nothing"),
        MacroInfo("{{original}}", "Original text where a script/macro context provides it"),
        MacroInfo("{{outlet::NAME}}", "Insert World Info outlet entry"),
    )

    private const val MAX_PASSES = 6
    private val MACRO = Regex("\\{\\{([^{}]*)\\}\\}")
    private val TRIM = Regex("(?i)(?:\\r?\\n)*\\{\\{trim\\}\\}(?:\\r?\\n)*")

    fun expand(text: String, ctx: MacroContext): String {
        if (text.isEmpty() || !text.contains("{{")) return text
        var current = TRIM.replace(text) { "" }
        var pass = 0
        while (pass++ < MAX_PASSES) {
            val next = expandPass(current, ctx, 0)
            if (next == current) break
            current = next
        }
        return current
    }

    private fun expandPass(text: String, ctx: MacroContext, depth: Int): String {
        if (depth > 4 || !text.contains("{{")) return text
        return MACRO.replace(text) { m ->
            eval(m.groupValues[1], ctx, depth) ?: m.value
        }
    }

    private fun eval(raw: String, ctx: MacroContext, depth: Int): String? {
        val body = raw.trim()
        if (body.isEmpty()) return null
        val lower = body.lowercase(Locale.ROOT)
        when (lower) {
            "char" -> return ctx.charName
            "user" -> return ctx.userName
            "persona" -> return ctx.personaName.ifEmpty { ctx.userName }
            "description" -> return ctx.charDescription
            "personality" -> return ctx.charPersonality
            "scenario" -> return ctx.charScenario
            "examples" -> return ctx.charExamples
            "group" -> return ctx.groups.joinToString(", ")
            "newline" -> return "\n"
            "trim", "noop" -> return ""
            "original" -> return ctx.original
            "chatid" -> return ctx.chatId
            "turn" -> return ctx.turn.toString()
            "messagecount" -> return ctx.messages.size.toString()
            "lastmessage" -> return ctx.messages.lastOrNull()?.content.orEmpty()
            "lastusermessage" -> return ctx.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
            "lastcharmessage" -> return ctx.messages.lastOrNull { it.role == "assistant" }?.content.orEmpty()
            "lastmessageid" -> return ctx.messages.lastOrNull()?.id.orEmpty()
            "firstincludedmessageid" -> return ctx.messages.firstOrNull()?.id.orEmpty()
            "lastincludedmessageid" -> return ctx.messages.lastOrNull()?.id.orEmpty()
            "date", "time", "datetime", "isodate", "isotime", "isodatetime", "weekday" -> return timeMacro(lower, null, ctx)
        }
        if (lower.startsWith("roll ")) return roll(lower.removePrefix("roll ").trim(), ctx)
        val sepIndex = when {
            body.contains("::") -> body.indexOf("::")
            body.contains(":") -> body.indexOf(":")
            else -> -1
        }
        if (sepIndex >= 0) {
            val sep = if (body.startsWith("::", sepIndex)) "::" else ":"
            val head = body.substring(0, sepIndex).trim().lowercase(Locale.ROOT)
            val rest = body.substring(sepIndex + sep.length)
            return evalWithArgs(head, rest, sep, ctx, depth)
        }
        return null
    }

    private fun evalWithArgs(head: String, rest: String, sep: String, ctx: MacroContext, depth: Int): String? {
        when (head) {
            "date", "time", "datetime", "isodate", "isotime", "isodatetime", "weekday" -> return timeMacro(head, rest, ctx)
            "random" -> {
                val options = options(rest, sep)
                if (options.isEmpty()) return ""
                return options[ctx.random.nextInt(options.size)]
            }
            "pick" -> {
                val options = options(rest, sep)
                if (options.isEmpty()) return ""
                val seed = (ctx.chatId + ":" + ctx.turn).hashCode().toLong() xor rest.hashCode().toLong()
                return options[Random(seed).nextInt(options.size)]
            }
            "roll" -> return roll(rest.trim(), ctx)
            "setvar", "setglobalvar" -> {
                val parts = varParts(rest, sep)
                if (parts.size < 2) return ""
                val name = parts[0].trim()
                if (name.isEmpty()) return ""
                val value = expandPass(parts.drop(1).joinToString("::"), ctx, depth + 1)
                if (head == "setvar") ctx.vars[name] = value else ctx.globalVars[name] = value
                return ""
            }
            "getvar", "getglobalvar", "var" -> {
                val parts = varParts(rest, sep)
                val name = parts.firstOrNull()?.trim().orEmpty()
                if (name.isEmpty()) return ""
                val map = if (head == "getglobalvar") ctx.globalVars else ctx.vars
                return map[name] ?: parts.getOrNull(1) ?: ""
            }
            "addvar", "addglobalvar" -> {
                val parts = varParts(rest, sep)
                if (parts.size < 2) return ""
                val name = parts[0].trim()
                if (name.isEmpty()) return ""
                val value = expandPass(parts.drop(1).joinToString("::"), ctx, depth + 1)
                val map = if (head == "addglobalvar") ctx.globalVars else ctx.vars
                map[name] = addValues(map[name], value)
                return ""
            }
            "incvar", "decvar", "incglobalvar", "decglobalvar" -> {
                val name = varParts(rest, sep).firstOrNull()?.trim().orEmpty()
                if (name.isEmpty()) return ""
                val map = if (head.endsWith("globalvar")) ctx.globalVars else ctx.vars
                val delta = if (head.startsWith("inc")) 1 else -1
                val current = map[name]?.trim()?.toDoubleOrNull() ?: 0.0
                map[name] = formatNumber(current + delta)
                return ""
            }
            "outlet" -> {
                val name = (if (sep == "::") rest else rest).trim()
                if (name.isEmpty()) return ""
                return ctx.outlets[name] ?: ""
            }
            else -> return null
        }
    }

    private fun options(rest: String, sep: String): List<String> {
        return if (sep == "::") rest.split("::").map { it.trim() }
        else rest.split(",").map { it.trim() }
    }

    private fun varParts(rest: String, sep: String): List<String> {
        if (sep == "::") return rest.split("::")
        val idx = rest.indexOf(':')
        return if (idx >= 0) listOf(rest.substring(0, idx), rest.substring(idx + 1)) else listOf(rest)
    }

    private fun addValues(existing: String?, value: String): String {
        val a = existing?.trim()?.toDoubleOrNull()
        val b = value.trim().toDoubleOrNull()
        return if (a != null && b != null) formatNumber(a + b) else existing.orEmpty() + value
    }

    private fun formatNumber(value: Double): String =
        if (value == Math.floor(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()

    private fun timeMacro(name: String, arg: String?, ctx: MacroContext): String {
        val pattern = arg?.takeIf { it.isNotEmpty() } ?: when (name) {
            "date", "isodate" -> "yyyy-MM-dd"
            "time", "isotime" -> "HH:mm"
            "datetime", "isodatetime" -> "yyyy-MM-dd HH:mm"
            "weekday" -> "EEEE"
            else -> "yyyy-MM-dd HH:mm"
        }
        return try {
            SimpleDateFormat(pattern, ctx.locale).apply { timeZone = ctx.timeZone }.format(Date(ctx.clock()))
        } catch (_: Exception) {
            ""
        }
    }

    private val DICE = Regex("^\\s*(\\d*)\\s*[dD]\\s*(\\d+)\\s*(?:([+-])\\s*(\\d+))?\\s*$")
    private val NUMBER_ONLY = Regex("^\\s*(\\d+)\\s*$")

    private fun roll(expr: String, ctx: MacroContext): String? {
        if (expr.isEmpty()) return null
        NUMBER_ONLY.matchEntire(expr)?.let { m ->
            val sides = m.groupValues[1].toIntOrNull()?.coerceIn(1, 1000) ?: return null
            return (ctx.random.nextInt(sides) + 1).toString()
        }
        val m = DICE.matchEntire(expr) ?: return null
        val count = (m.groupValues[1].toIntOrNull() ?: 1).coerceIn(1, 100)
        val sides = m.groupValues[2].toIntOrNull()?.coerceIn(1, 1000) ?: return null
        val sign = if (m.groupValues[3] == "-") -1 else 1
        val modifier = (m.groupValues[4].toIntOrNull() ?: 0) * sign
        var total = modifier
        repeat(count) { total += ctx.random.nextInt(sides) + 1 }
        return total.toString()
    }
}
