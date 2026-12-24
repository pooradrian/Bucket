package com.bucket.prompt

import com.bucket.chat.ChatTurn
import com.bucket.data.transfer.Attachment
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.WorldRole
import kotlin.math.ceil

data class PromptCharacter(
    val id: String,
    val name: String,
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val exampleMessages: String = "",
    val writingStyle: String = "",
    val personaId: String? = null,
)

data class QuickChar(val id: String, val name: String, val description: String = "", val personality: String = "")

data class PromptMessage(
    val id: String,
    val role: String,
    val content: String,
    val characterId: String? = null,
    val speakerName: String? = null,
    val attachments: List<Attachment> = emptyList(),
)

/** Must stay byte-identical to 1.x (GoldenPromptTest). Token estimates are ceil(length / 4) by design. */
object PromptEngine {
    fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else ceil(text.length / 4.0).toInt()

    private fun buildCharBlock(
        c: PromptCharacter,
        nameLabel: String = "Name",
        exampleTop: String? = null,
        exampleBottom: String? = null,
    ): String {
        val parts = mutableListOf("$nameLabel: ${c.name}")
        if (c.description.isNotEmpty()) parts += "Description: ${c.description}"
        if (c.personality.isNotEmpty()) parts += "Personality: ${c.personality}"
        if (c.writingStyle.isNotEmpty()) parts += "Writing style: ${c.writingStyle}"
        if (c.scenario.isNotEmpty()) parts += "Scenario: ${c.scenario}"
        if (!exampleTop.isNullOrEmpty()) parts += exampleTop
        if (c.exampleMessages.isNotEmpty()) parts += "Example messages:\n${c.exampleMessages}"
        if (!exampleBottom.isNullOrEmpty()) parts += exampleBottom
        return parts.joinToString("\n")
    }

    private fun buildQuickCharBlock(qc: QuickChar): String =
        buildCharBlock(PromptCharacter(qc.id, qc.name, qc.description, qc.personality), "Quick character")

    private fun resolveUserDescription(c: PromptCharacter, config: PromptConfig): String {
        if (!c.personaId.isNullOrEmpty()) {
            config.personas.firstOrNull { it.id == c.personaId }?.let { p ->
                return if (p.name.isNotEmpty()) "User: ${p.name}\n${p.description}" else "User description: ${p.description}"
            }
        }
        val ud = config.userDescription
        return if (ud.isNotEmpty()) "User description: $ud" else ""
    }

    private class Extras(
        val qc: QuickChar? = null,
        val charBlock: String? = null,
        val groupInstruction: String? = null,
        val lorebook: String? = null,
        val memory: String? = null,
        val world: WorldInjections? = null,
    )

    private class WorldBuckets(
        val before: String?,
        val after: String?,
        val exampleTop: String?,
        val exampleBottom: String?,
        val outlets: Map<String, String>,
        val depth: List<WorldInjection>,
    )

    private fun worldBuckets(world: WorldInjections?): WorldBuckets? {
        if (world == null || world.isEmpty) return null
        val active = world.entries.filter { it.content.isNotEmpty() && it.position != WorldPosition.Outlet }
        val outlets = LinkedHashMap<String, String>()
        for ((k, v) in world.outlets) {
            val key = k.trim()
            if (key.isNotEmpty() && v.isNotEmpty()) outlets[key] = v
        }
        if (active.isEmpty() && outlets.isEmpty()) return null
        fun bucket(vararg positions: WorldPosition): String? =
            active.filter { it.position in positions }
                .sortedWith(compareBy({ it.order }, { it.uid }, { it.bookId }))
                .joinToString("\n") { it.content }
                .takeIf { it.isNotEmpty() }
        return WorldBuckets(
            before = bucket(WorldPosition.BeforeChar, WorldPosition.AntTop),
            after = bucket(WorldPosition.AfterChar, WorldPosition.AntBottom),
            exampleTop = bucket(WorldPosition.ExampleTop),
            exampleBottom = bucket(WorldPosition.ExampleBottom),
            outlets = outlets,
            depth = active.filter { it.position == WorldPosition.AtDepth },
        )
    }

    private fun wrapCharBlock(block: String, before: String?, after: String?): String =
        listOfNotNull(
            before?.takeIf { it.isNotEmpty() },
            block.takeIf { it.isNotEmpty() },
            after?.takeIf { it.isNotEmpty() },
        ).joinToString("\n")

    private fun joinNonEmpty(vararg parts: String?): String? =
        parts.filterNot { it.isNullOrEmpty() }.joinToString("\n").takeIf { it.isNotEmpty() }

    private val MANY_NEWLINES = Regex("\n{3,}")

    private fun resolvePlaceholders(template: String, c: PromptCharacter, userDescription: String, x: Extras): String {
        val quickName = x.qc?.name ?: c.name
        val quickDesc = if (x.qc != null) x.qc.description else c.description
        val quickPers = if (x.qc != null) x.qc.personality else c.personality
        val wb = worldBuckets(x.world)
        val nameLabel = if (x.qc != null) "Base character" else "Name"
        val anchored = wb != null && template.contains("\$CHARBLOCK\$")
        val charBlock = if (x.charBlock != null) {
            if (!anchored) x.charBlock
            else wrapCharBlock(x.charBlock!!, joinNonEmpty(wb!!.before, wb.exampleTop), joinNonEmpty(wb.exampleBottom, wb.after))
        } else if (!anchored) {
            buildCharBlock(c, nameLabel)
        } else {
            wrapCharBlock(buildCharBlock(c, nameLabel, wb!!.exampleTop, wb.exampleBottom), wb.before, wb.after)
        }
        val replacements = listOf(
            "\$CHARNAME\$" to c.name,
            "\$CHARDESC\$" to c.description,
            "\$CHARPERSONALITY\$" to c.personality,
            "\$CHARWRITINGSTYLE\$" to c.writingStyle,
            "\$CHARSCENARIO\$" to c.scenario,
            "\$CHAREXAMPLES\$" to c.exampleMessages,
            "\$CHARBLOCK\$" to charBlock,
            "\$PERSONALITY\$" to c.personality,
            "\$WRITINGSTYLE\$" to c.writingStyle,
            "\$SCENARIO\$" to c.scenario,
            "\$EXAMPLES\$" to c.exampleMessages,
            "\$QUICKCHARNAME\$" to quickName,
            "\$QUICKCHARDESC\$" to quickDesc,
            "\$QUICKCHARPERSONALITY\$" to quickPers,
            "\$QUICKCHARBLOCK\$" to (x.qc?.let(::buildQuickCharBlock) ?: ""),
            "\$USRDESC\$" to userDescription,
            "\$LOREBOOK\$" to (x.lorebook ?: ""),
            "\$MEMORY\$" to (x.memory ?: ""),
            "\$GROUPINSTRUCTION\$" to (x.groupInstruction ?: ""),
        )
        var result = template
        for ((ph, v) in replacements) result = result.replace(ph, v)
        if (wb != null) result = WorldInfoPrompt.replaceOutlets(result, wb.outlets)
        return jsTrim(MANY_NEWLINES.replace(result, "\n\n"))
    }

    /** JS String.prototype.trim (ECMAScript whitespace + line terminators). */
    internal fun jsTrim(s: String): String {
        fun ws(ch: Char) = ch in "\t\n\u000B\u000C\r \u00A0\u1680\u2028\u2029\u202F\u205F\u3000\uFEFF" || ch in '\u2000'..'\u200A'
        var start = 0
        var end = s.length
        while (start < end && ws(s[start])) start++
        while (end > start && ws(s[end - 1])) end--
        return s.substring(start, end)
    }

    private fun joinSystem(prefix: String, suffix: String) = listOf(prefix, suffix).filter { it.isNotEmpty() }.joinToString("\n\n")

    fun stripSpeakerNamePrefixes(content: String, names: List<String?>): String {
        var result = content
        for (name in names) {
            if (name.isNullOrEmpty()) continue
            val re = Regex("^" + JS_WS + "*\\[" + JS_WS + "*" + Regex.escape(name) + JS_WS + "*\\]:" + JS_WS + "*")
            result = re.replaceFirst(result, "")
        }
        return result
    }

    /** JS `\s`: whitespace incl. line terminators and Unicode spaces. */
    private const val JS_WS = "[\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]"

    private fun speakerName(m: PromptMessage, c: PromptCharacter, qc: QuickChar?, quickCharacters: List<QuickChar>): String {
        val id = m.characterId
        if (!id.isNullOrEmpty()) {
            if (id == c.id) return c.name
            if (qc != null && id == qc.id) return qc.name
            quickCharacters.firstOrNull { it.id == id }?.let { return it.name }
            if (!m.speakerName.isNullOrEmpty()) return m.speakerName
        }
        return c.name
    }

    /** RN `Number(config.historyCutoffAmount) || 20`. */
    fun cutoffAmount(config: PromptConfig): Double {
        val n = PromptConfig.jsNumber(config.historyCutoffAmount)
        return if (n == null || n == 0.0) 20.0 else n
    }

    private val THINK_BLOCK = Regex("<think>.*?(</think>|$)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun stripThinking(content: String): String = content.replace(THINK_BLOCK, "").trim()

    /** Stripping runs before the cutoff, so token mode fits more history; replies that were only thinking are dropped. */
    fun prepareHistory(history: List<PromptMessage>, strip: Boolean): List<PromptMessage> =
        if (!strip) history
        else history.mapNotNull { m ->
            if (m.role == "user") m else stripThinking(m.content).takeIf { it.isNotEmpty() }?.let { m.copy(content = it) }
        }

    private fun historyFor(history: List<PromptMessage>, config: PromptConfig) =
        sliceHistory(prepareHistory(history, config.stripThinkingFromHistory), config.historyCutoffMode, cutoffAmount(config))

    /** Any mode other than "messages" counts tokens. */
    private fun sliceHistory(history: List<PromptMessage>, mode: String, amount: Double): List<PromptMessage> {
        if (mode == "messages") return jsSliceFromEnd(history, amount)
        var tokens = 0.0
        val out = ArrayDeque<PromptMessage>()
        for (i in history.indices.reversed()) {
            val t = estimateTokens(history[i].content)
            if (tokens + t > amount) break
            tokens += t
            out.addFirst(history[i])
        }
        return out
    }

    /** `arr.slice(-amount)` with JS ToIntegerOrInfinity on a possibly fractional/negative amount. */
    private fun <T> jsSliceFromEnd(list: List<T>, amount: Double): List<T> {
        val start = -amount
        val rel = if (start.isInfinite()) start else (if (start < 0) ceil(start) else Math.floor(start))
        val len = list.size
        val from = when {
            rel < 0 -> maxOf(len + rel, 0.0)
            else -> minOf(rel, len.toDouble())
        }.toInt()
        return list.subList(from, len)
    }

    fun historyUsageRatio(history: List<PromptMessage>, mode: String, amount: Double): Double {
        if (amount <= 0) return 0.0
        val used = if (mode == "messages") history.size.toDouble() else history.sumOf { estimateTokens(it.content) }.toDouble()
        return minOf(1.0, used / amount)
    }

    fun historyWithoutLatestUserTurn(history: List<PromptMessage>, userMessage: String): List<PromptMessage> {
        val last = history.lastOrNull()
        return if (userMessage.isNotEmpty() && last != null && last.role == "user" && last.content == userMessage) history.dropLast(1) else history
    }

    fun withLatestAttachments(turns: List<ChatTurn>, fullHistory: List<PromptMessage>, userMessage: String): List<ChatTurn> {
        val last = fullHistory.lastOrNull()
        if (userMessage.isEmpty() || last == null || last.role != "user" || last.content != userMessage || last.attachments.isEmpty()) {
            return turns
        }
        val idx = turns.indexOfLast { it.role == "user" && it.content == userMessage }
        if (idx < 0) return turns
        val target = turns[idx]
        return turns.toMutableList().apply { this[idx] = target.copy(attachments = last.attachments) }
    }

    private fun applyWorldDepth(turns: List<ChatTurn>, world: WorldInjections?): List<ChatTurn> {
        if (world == null || world.entries.isEmpty()) return turns
        val depthEntries = world.entries.filter { it.position == WorldPosition.AtDepth && it.content.isNotEmpty() }
        if (depthEntries.isEmpty()) return turns
        var lead = 0
        while (lead < turns.size && turns[lead].role == "system") lead++
        val core = turns.subList(lead, turns.size)
        val byIndex = HashMap<Int, MutableList<WorldInjection>>()
        for (w in depthEntries) {
            val idx = if (w.depth <= 0) core.size else (core.size - w.depth).coerceIn(0, core.size)
            byIndex.getOrPut(idx) { mutableListOf() } += w
        }
        fun roleOf(role: WorldRole): String = when (role) {
            WorldRole.System -> "system"
            WorldRole.User -> "user"
            WorldRole.Assistant -> "assistant"
        }
        val out = ArrayList<ChatTurn>(turns.size + depthEntries.size)
        for (i in 0 until lead) out += turns[i]
        for (i in 0..core.size) {
            byIndex[i]?.sortedWith(compareByDescending<WorldInjection> { it.order }.thenBy { it.uid }.thenBy { it.bookId })?.forEach { w ->
                out += ChatTurn(roleOf(w.role), w.content)
            }
            if (i < core.size) out += core[i]
        }
        return out
    }

    private fun systemFor(template: PromptConfig, c: PromptCharacter, ud: String, x: Extras): ChatTurn {
        val wb = worldBuckets(x.world)
        val prefix = resolvePlaceholders(template.prefix, c, ud, x)
        val suffix = resolvePlaceholders(template.suffix, c, ud, x)
        val hasBlock = template.prefix.contains("\$CHARBLOCK\$") || template.suffix.contains("\$CHARBLOCK\$")
        if (wb == null || hasBlock) return ChatTurn("system", joinSystem(prefix, suffix))
        val top = joinNonEmpty(wb.before, wb.exampleTop)
        val bottom = joinNonEmpty(wb.exampleBottom, wb.after)
        if (top == null && bottom == null) return ChatTurn("system", joinSystem(prefix, suffix))
        val wrapped = listOfNotNull(
            top,
            joinSystem(prefix, suffix).takeIf { it.isNotEmpty() },
            bottom,
        ).joinToString("\n")
        return ChatTurn("system", jsTrim(MANY_NEWLINES.replace(wrapped, "\n\n")))
    }

    fun buildPrompt(
        c: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String? = null,
        qc: QuickChar? = null,
        quickCharacters: List<QuickChar> = emptyList(),
        memory: String? = null,
        world: WorldInjections? = null,
    ): List<ChatTurn> {
        val ud = resolveUserDescription(c, config)
        val out = mutableListOf(systemFor(config, c, ud, Extras(qc = qc, lorebook = lorebook, memory = memory, world = world)))
        for (m in historyFor(history, config)) {
            out += if (m.role == "user") ChatTurn("user", m.content, m.attachments)
            else ChatTurn("assistant", "[${speakerName(m, c, qc, quickCharacters)}]: ${m.content}")
        }
        out += ChatTurn("user", userMessage)
        return applyWorldDepth(out, world)
    }

    fun buildContinuePrompt(
        c: PromptCharacter,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String? = null,
        qc: QuickChar? = null,
        quickCharacters: List<QuickChar> = emptyList(),
        memory: String? = null,
        world: WorldInjections? = null,
    ): List<ChatTurn> {
        val ud = resolveUserDescription(c, config)
        val out = mutableListOf(systemFor(config, c, ud, Extras(qc = qc, lorebook = lorebook, memory = memory, world = world)))
        for (m in historyFor(history, config)) {
            out += if (m.role == "user") ChatTurn("user", m.content, m.attachments)
            else ChatTurn("assistant", "[${speakerName(m, c, qc, quickCharacters)}]: ${m.content}")
        }
        out += ChatTurn("user", "[Continue your previous reply exactly where it left off. Do not repeat any earlier text.]")
        return applyWorldDepth(out, world)
    }

    private fun groupInstruction(members: List<PromptCharacter>, selected: PromptCharacter) =
        "You are roleplaying as multiple characters in a group conversation. The characters are:\n" +
            members.joinToString("\n") { "- ${it.name}" } +
            "\n\nThe user has selected **${selected.name}** to respond next. Write ONLY as ${selected.name}. " +
            "Stay in character and respond naturally to the conversation.\n\nIMPORTANT: In the conversation history below, " +
            "messages from each character are prefixed with their name in brackets, like [CharacterName]: message. " +
            "Use this to understand who said what."

    private fun groupHistory(members: List<PromptCharacter>, history: List<PromptMessage>, config: PromptConfig): List<ChatTurn> =
        historyFor(history, config).map { m ->
            if (m.role == "user") {
                ChatTurn("user", m.content, m.attachments)
            } else {
                val name = members.firstOrNull { it.id == m.characterId }?.name ?: m.speakerName
                ChatTurn("assistant", if (!name.isNullOrEmpty()) "[$name]: ${m.content}" else m.content)
            }
        }

    fun buildGroupPrompt(
        members: List<PromptCharacter>,
        selected: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String? = null,
        memory: String? = null,
        world: WorldInjections? = null,
    ): List<ChatTurn> {
        val ud = resolveUserDescription(selected, config)
        val x = Extras(
            charBlock = members.joinToString("\n\n---\n\n") { buildCharBlock(it) },
            groupInstruction = groupInstruction(members, selected),
            lorebook = lorebook,
            memory = memory,
            world = world,
        )
        return applyWorldDepth(
            listOf(systemFor(config, selected, ud, x)) + groupHistory(members, history, config) + ChatTurn("user", userMessage),
            world,
        )
    }

    fun buildGroupContinuePrompt(
        members: List<PromptCharacter>,
        selected: PromptCharacter,
        history: List<PromptMessage>,
        config: PromptConfig,
        memory: String? = null,
        world: WorldInjections? = null,
    ): List<ChatTurn> {
        val ud = resolveUserDescription(selected, config)
        val x = Extras(
            charBlock = members.joinToString("\n\n---\n\n") { buildCharBlock(it) },
            groupInstruction = groupInstruction(members, selected),
            memory = memory,
            world = world,
        )
        return applyWorldDepth(
            listOf(systemFor(config, selected, ud, x)) + groupHistory(members, history, config) +
                ChatTurn(
                    "user",
                    "[Continue your previous reply as ${selected.name} exactly where it left off. Do not repeat any earlier text.]",
                ),
            world,
        )
    }

    fun buildQuickCharacterPrompt(
        qc: QuickChar,
        parent: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        continueMode: Boolean = false,
        quickCharacters: List<QuickChar> = emptyList(),
        world: WorldInjections? = null,
    ): List<ChatTurn> {
        val trimmed = historyWithoutLatestUserTurn(history, userMessage)
        val qcConfig = config.with("prefix" to config.quickCharacterPrompt)
        return if (continueMode) {
            buildContinuePrompt(parent, trimmed, qcConfig, null, qc, quickCharacters, world = world)
        } else {
            buildPrompt(parent, userMessage, trimmed, qcConfig, null, qc, quickCharacters, world = world)
        }
    }
}
