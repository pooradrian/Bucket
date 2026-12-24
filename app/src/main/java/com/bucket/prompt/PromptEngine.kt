package com.bucket.prompt

import com.bucket.chat.ChatTurn
import com.bucket.data.transfer.Attachment
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.WorldRole
import kotlin.math.ceil
import kotlin.random.Random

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

    private fun text(value: String, macro: MacroContext?, expand: Boolean): String =
        if (expand && macro != null && value.contains("{{")) MacroEngine.expand(value, macro) else value

    private fun buildCharBlock(
        c: PromptCharacter,
        nameLabel: String = "Name",
        exampleTop: String? = null,
        exampleBottom: String? = null,
        macro: MacroContext? = null,
        expand: Boolean = false,
    ): String {
        val parts = mutableListOf("$nameLabel: ${text(c.name, macro, expand)}")
        val description = text(c.description, macro, expand)
        if (description.isNotEmpty()) parts += "Description: $description"
        val personality = text(c.personality, macro, expand)
        if (personality.isNotEmpty()) parts += "Personality: $personality"
        val writingStyle = text(c.writingStyle, macro, expand)
        if (writingStyle.isNotEmpty()) parts += "Writing style: $writingStyle"
        val scenario = text(c.scenario, macro, expand)
        if (scenario.isNotEmpty()) parts += "Scenario: $scenario"
        if (!exampleTop.isNullOrEmpty()) parts += exampleTop
        val examples = text(c.exampleMessages, macro, expand)
        if (examples.isNotEmpty()) parts += "Example messages:\n$examples"
        if (!exampleBottom.isNullOrEmpty()) parts += exampleBottom
        return parts.joinToString("\n")
    }

    private fun buildQuickCharBlock(
        qc: QuickChar,
        macro: MacroContext? = null,
        expand: Boolean = false,
    ): String = buildCharBlock(
        PromptCharacter(qc.id, qc.name, qc.description, qc.personality),
        "Quick character",
        macro = macro,
        expand = expand,
    )

    private fun resolveUserDescription(
        c: PromptCharacter,
        config: PromptConfig,
        macro: MacroContext? = null,
        expand: Boolean = false,
    ): String {
        if (!c.personaId.isNullOrEmpty()) {
            config.personas.firstOrNull { it.id == c.personaId }?.let { p ->
                val name = text(p.name, macro, expand)
                val desc = text(p.description, macro, expand)
                return if (name.isNotEmpty()) "User: $name\n$desc" else "User description: $desc"
            }
        }
        val ud = text(config.userDescription, macro, expand)
        return if (ud.isNotEmpty()) "User description: $ud" else ""
    }

    private fun userName(c: PromptCharacter, config: PromptConfig, macro: MacroContext? = null, expand: Boolean = false): String {
        if (!c.personaId.isNullOrEmpty()) {
            config.personas.firstOrNull { it.id == c.personaId }?.let { p ->
                val name = text(p.name, macro, expand)
                if (name.isNotBlank()) return name
            }
        }
        return "User"
    }

    private fun personaName(c: PromptCharacter, config: PromptConfig, macro: MacroContext? = null, expand: Boolean = false): String {
        if (!c.personaId.isNullOrEmpty()) {
            config.personas.firstOrNull { it.id == c.personaId }?.let { p ->
                val name = text(p.name, macro, expand)
                if (name.isNotBlank()) return name
            }
        }
        return ""
    }

    private fun macroFor(c: PromptCharacter, config: PromptConfig, macro: MacroContext?): MacroContext {
        if (macro != null) return macro
        val persona = personaName(c, config)
        return MacroContext(
            charName = c.name,
            userName = userName(c, config),
            personaName = persona,
            charDescription = c.description,
            charPersonality = c.personality,
            charScenario = c.scenario,
            charExamples = c.exampleMessages,
            random = Random(0),
        )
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

    private fun cleanup(text: String): String = jsTrim(MANY_NEWLINES.replace(text, "\n\n"))

    private fun resolvePlaceholders(
        template: String,
        c: PromptCharacter,
        userDescription: String,
        x: Extras,
        macro: MacroContext? = null,
        expandMacros: Boolean = false,
        worldAnchors: Boolean = true,
    ): String {
        val wb = worldBuckets(x.world)
        val em = if (wb != null && macro != null) macro.withOutlets(wb.outlets) else macro
        val expand = expandMacros && em != null
        val source = if (expand) MacroEngine.expand(template, em!!) else template
        fun ex(value: String) = if (expand) MacroEngine.expand(value, em!!) else value
        val quickName = ex(x.qc?.name ?: c.name)
        val quickDesc = ex(if (x.qc != null) x.qc.description else c.description)
        val quickPers = ex(if (x.qc != null) x.qc.personality else c.personality)
        val nameLabel = if (x.qc != null) "Base character" else "Name"
        val anchored = worldAnchors && wb != null && source.contains("\$CHARBLOCK\$")
        val charBlock = if (x.charBlock != null) {
            if (!anchored) x.charBlock
            else wrapCharBlock(x.charBlock!!, joinNonEmpty(wb!!.before, wb.exampleTop), joinNonEmpty(wb.exampleBottom, wb.after))
        } else if (!anchored) {
            buildCharBlock(c, nameLabel, macro = em, expand = expand)
        } else {
            wrapCharBlock(buildCharBlock(c, nameLabel, wb!!.exampleTop, wb.exampleBottom, em, expand), wb.before, wb.after)
        }
        val replacements = listOf(
            "\$CHARNAME\$" to ex(c.name),
            "\$CHARDESC\$" to ex(c.description),
            "\$CHARPERSONALITY\$" to ex(c.personality),
            "\$CHARWRITINGSTYLE\$" to ex(c.writingStyle),
            "\$CHARSCENARIO\$" to ex(c.scenario),
            "\$CHAREXAMPLES\$" to ex(c.exampleMessages),
            "\$CHARBLOCK\$" to charBlock,
            "\$PERSONALITY\$" to ex(c.personality),
            "\$WRITINGSTYLE\$" to ex(c.writingStyle),
            "\$SCENARIO\$" to ex(c.scenario),
            "\$EXAMPLES\$" to ex(c.exampleMessages),
            "\$QUICKCHARNAME\$" to quickName,
            "\$QUICKCHARDESC\$" to quickDesc,
            "\$QUICKCHARPERSONALITY\$" to quickPers,
            "\$QUICKCHARBLOCK\$" to (x.qc?.let { buildQuickCharBlock(it, em, expand) } ?: ""),
            "\$USRDESC\$" to userDescription,
            "\$LOREBOOK\$" to (x.lorebook ?: ""),
            "\$MEMORY\$" to (x.memory ?: ""),
            "\$GROUPINSTRUCTION\$" to (x.groupInstruction ?: ""),
        )
        var result = source
        for ((ph, v) in replacements) result = result.replace(ph, v)
        if (wb != null) result = WorldInfoPrompt.replaceOutlets(result, wb.outlets)
        return cleanup(result)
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

    private data class DepthInsertion(
        val depth: Int,
        val role: String,
        val content: String,
        val order: Int,
        val uid: Int,
        val bookId: String,
    )

    private fun roleString(role: WorldRole): String = when (role) {
        WorldRole.System -> "system"
        WorldRole.User -> "user"
        WorldRole.Assistant -> "assistant"
    }

    private data class LayoutPrompt(
        val turns: List<ChatTurn>,
        val historyStart: Int,
        val post: List<ChatTurn>,
    )

    private fun applyDepth(
        turns: List<ChatTurn>,
        world: WorldInjections?,
        authorNote: DepthInsertion?,
        historyStart: Int? = null,
    ): List<ChatTurn> {
        val depthEntries = world?.entries?.filter { it.position == WorldPosition.AtDepth && it.content.isNotEmpty() }.orEmpty()
        if (depthEntries.isEmpty() && authorNote == null) return turns
        val lead = if (historyStart != null) {
            historyStart.coerceIn(0, turns.size)
        } else {
            var idx = 0
            while (idx < turns.size && turns[idx].role == "system") idx++
            idx
        }
        val core = turns.subList(lead, turns.size)
        val insertions = ArrayList<DepthInsertion>(depthEntries.size + 1)
        depthEntries.forEach { w ->
            insertions += DepthInsertion(w.depth, roleString(w.role), w.content, w.order, w.uid, w.bookId)
        }
        if (authorNote != null && authorNote.content.isNotEmpty()) insertions += authorNote
        val byIndex = HashMap<Int, MutableList<DepthInsertion>>()
        for (ins in insertions) {
            val idx = if (ins.depth <= 0) core.size else (core.size - ins.depth).coerceIn(0, core.size)
            byIndex.getOrPut(idx) { mutableListOf() } += ins
        }
        val out = ArrayList<ChatTurn>(turns.size + insertions.size)
        for (i in 0 until lead) out += turns[i]
        for (i in 0..core.size) {
            byIndex[i]?.sortedWith(
                compareByDescending<DepthInsertion> { it.order }
                    .thenBy { it.uid }
                    .thenBy { it.bookId },
            )?.forEach { ins ->
                out += ChatTurn(ins.role, ins.content)
            }
            if (i < core.size) out += core[i]
        }
        return out
    }

    private fun systemFor(
        template: PromptConfig,
        c: PromptCharacter,
        ud: String,
        x: Extras,
        macro: MacroContext,
        expandMacros: Boolean,
    ): ChatTurn {
        val wb = worldBuckets(x.world)
        val prefix = resolvePlaceholders(template.prefix, c, ud, x, macro, expandMacros)
        val suffix = resolvePlaceholders(template.suffix, c, ud, x, macro, expandMacros)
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
        return ChatTurn("system", cleanup(wrapped))
    }

    private fun authorNoteTurn(
        config: PromptConfig,
        c: PromptCharacter,
        ud: String,
        x: Extras,
        macro: MacroContext,
    ): DepthInsertion? {
        if (!config.authorNoteEnabled || config.authorNoteText.isBlank()) return null
        val content = resolvePlaceholders(config.authorNoteText, c, ud, x, macro, expandMacros = true)
        if (content.isBlank()) return null
        return DepthInsertion(
            depth = config.authorNoteDepth,
            role = config.authorNoteRole,
            content = content,
            order = Int.MIN_VALUE,
            uid = Int.MAX_VALUE,
            bookId = "",
        )
    }

    private fun finishPrompt(
        turns: List<ChatTurn>,
        config: PromptConfig,
        c: PromptCharacter,
        ud: String,
        x: Extras,
        world: WorldInjections?,
        macro: MacroContext,
        postTurns: List<ChatTurn> = emptyList(),
        historyStart: Int? = null,
    ): List<ChatTurn> {
        val note = authorNoteTurn(config, c, ud, x, macro)
        var out = applyDepth(turns, world, note, historyStart)
        if (postTurns.isNotEmpty()) out = out + postTurns
        if (config.postHistoryInstructions.isNotBlank()) {
            val post = resolvePlaceholders(config.postHistoryInstructions, c, ud, x, macro, expandMacros = true)
            if (post.isNotBlank()) out = out + ChatTurn("system", post)
        }
        return out
    }

    private fun appendSectionTurn(list: MutableList<ChatTurn>, role: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val r = PromptLayouts.normalizeRole(role)
        val last = list.lastOrNull()
        if (last != null && last.role == r) {
            list[list.lastIndex] = last.copy(content = joinSystem(last.content, trimmed))
        } else {
            list += ChatTurn(r, trimmed)
        }
    }

    private fun buildWithLayout(
        c: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String?,
        qc: QuickChar?,
        quickCharacters: List<QuickChar>,
        memory: String?,
        world: WorldInjections?,
        macro: MacroContext,
        expandMacros: Boolean,
        continueMode: Boolean,
        groupMembers: List<PromptCharacter>?,
    ): LayoutPrompt {
        val ud = resolveUserDescription(c, config, macro, expandMacros)
        val charBlock = groupMembers?.joinToString("\n\n---\n\n") { member ->
            buildCharBlock(member, macro = macro, expand = expandMacros)
        }
        val groupInstruction = groupMembers?.let { groupInstruction(it, c) }
        val x = Extras(
            qc = qc,
            charBlock = charBlock,
            groupInstruction = groupInstruction,
            lorebook = lorebook,
            memory = memory,
            world = world,
        )
        val wb = worldBuckets(world)
        val layout = config.promptLayout
        val sections = layout.sections.filter { it.enabled }
        val historyIdx = sections.indexOfFirst { it.kind == PromptSectionKind.ChatHistory }.let { if (it < 0) sections.size else it }
        val hasWorldBefore = sections.any { it.kind == PromptSectionKind.WorldBefore }
        val hasWorldAfter = sections.any { it.kind == PromptSectionKind.WorldAfter }
        val explicitWorld = hasWorldBefore || hasWorldAfter
        val em = if (wb != null) macro.withOutlets(wb.outlets) else macro

        fun worldBucketText(kind: PromptSectionKind): String {
            if (wb == null) return ""
            val positions = if (kind == PromptSectionKind.WorldBefore) {
                setOf(WorldPosition.BeforeChar, WorldPosition.AntTop, WorldPosition.ExampleTop)
            } else {
                setOf(WorldPosition.ExampleBottom, WorldPosition.AntBottom, WorldPosition.AfterChar)
            }
            return world?.entries.orEmpty()
                .filter { it.content.isNotEmpty() && it.position in positions }
                .sortedWith(compareBy({ it.order }, { it.uid }, { it.bookId }))
                .joinToString("\n") { it.content }
        }

        fun renderSection(section: PromptSection): String {
            return when (section.kind) {
                PromptSectionKind.Template -> resolvePlaceholders(
                    section.content, c, ud, x, em, expandMacros, worldAnchors = !explicitWorld,
                )
                PromptSectionKind.CharacterBlock -> {
                    val nameLabel = if (qc != null) "Base character" else "Name"
                    val block = x.charBlock ?: buildCharBlock(
                        c,
                        nameLabel,
                        exampleTop = if (explicitWorld) null else wb?.exampleTop,
                        exampleBottom = if (explicitWorld) null else wb?.exampleBottom,
                        macro = em,
                        expand = expandMacros,
                    )
                    if (!explicitWorld && wb != null) wrapCharBlock(block, wb.before, wb.after) else block
                }
                PromptSectionKind.CharDescription -> text(c.description, em, expandMacros).takeIf { it.isNotEmpty() }?.let { "Description: $it" }.orEmpty()
                PromptSectionKind.CharPersonality -> text(c.personality, em, expandMacros).takeIf { it.isNotEmpty() }?.let { "Personality: $it" }.orEmpty()
                PromptSectionKind.Scenario -> text(c.scenario, em, expandMacros).takeIf { it.isNotEmpty() }?.let { "Scenario: $it" }.orEmpty()
                PromptSectionKind.Examples -> text(c.exampleMessages, em, expandMacros).takeIf { it.isNotEmpty() }?.let { "Example messages:\n$it" }.orEmpty()
                PromptSectionKind.Persona -> ud
                PromptSectionKind.WorldBefore -> worldBucketText(section.kind)
                PromptSectionKind.WorldAfter -> worldBucketText(section.kind)
                PromptSectionKind.QuickCharacter -> qc?.let { buildQuickCharBlock(it, em, expandMacros) }.orEmpty()
                PromptSectionKind.Lorebook -> lorebook.orEmpty()
                PromptSectionKind.Memory -> memory.orEmpty()
                PromptSectionKind.GroupInstruction -> groupInstruction.orEmpty()
                PromptSectionKind.ChatHistory -> ""
            }
        }

        val pre = mutableListOf<ChatTurn>()
        sections.subList(0, historyIdx).forEach { section ->
            if (section.kind == PromptSectionKind.ChatHistory) return@forEach
            appendSectionTurn(pre, section.role, renderSection(section))
        }

        val historyTurns = mutableListOf<ChatTurn>()
        if (groupMembers != null) {
            historyTurns += groupHistory(groupMembers, history, config)
        } else {
            for (m in historyFor(history, config)) {
                historyTurns += if (m.role == "user") {
                    ChatTurn("user", m.content, m.attachments)
                } else {
                    ChatTurn("assistant", "[${speakerName(m, c, qc, quickCharacters)}]: ${m.content}")
                }
            }
        }
        val currentTurn = when {
            continueMode && groupMembers != null ->
                ChatTurn("user", "[Continue your previous reply as ${c.name} exactly where it left off. Do not repeat any earlier text.]")
            continueMode -> ChatTurn("user", "[Continue your previous reply exactly where it left off. Do not repeat any earlier text.]")
            else -> ChatTurn("user", userMessage)
        }
        historyTurns += currentTurn

        val post = mutableListOf<ChatTurn>()
        sections.subList(historyIdx + 1, sections.size).forEach { section ->
            if (section.kind == PromptSectionKind.ChatHistory) return@forEach
            appendSectionTurn(post, section.role, renderSection(section))
        }
        return LayoutPrompt(pre + historyTurns, pre.size, post)
    }

    private fun buildNormal(
        c: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String?,
        qc: QuickChar?,
        quickCharacters: List<QuickChar>,
        memory: String?,
        world: WorldInjections?,
        macro: MacroContext?,
        continueMode: Boolean,
    ): List<ChatTurn> {
        val em = macroFor(c, config, macro)
        val expand = config.macroEngineEnabled
        val ud = resolveUserDescription(c, config, em, expand)
        val x = Extras(qc = qc, lorebook = lorebook, memory = memory, world = world)
        val layoutPrompt = if (config.promptLayout.enabled && qc == null) {
            buildWithLayout(
                c, userMessage, history, config, lorebook, qc, quickCharacters, memory, world, em, true,
                continueMode, groupMembers = null,
            )
        } else null
        val base = if (layoutPrompt != null) {
            layoutPrompt.turns
        } else {
            val out = mutableListOf(systemFor(config, c, ud, x, em, expand))
            for (m in historyFor(history, config)) {
                out += if (m.role == "user") {
                    ChatTurn("user", m.content, m.attachments)
                } else {
                    ChatTurn("assistant", "[${speakerName(m, c, qc, quickCharacters)}]: ${m.content}")
                }
            }
            out += if (continueMode) {
                ChatTurn("user", "[Continue your previous reply exactly where it left off. Do not repeat any earlier text.]")
            } else {
                ChatTurn("user", userMessage)
            }
            out
        }
        return finishPrompt(
            base, config, c, ud, x, world, em,
            postTurns = layoutPrompt?.post.orEmpty(),
            historyStart = layoutPrompt?.historyStart,
        )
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
        macro: MacroContext? = null,
    ): List<ChatTurn> = buildNormal(c, userMessage, history, config, lorebook, qc, quickCharacters, memory, world, macro, continueMode = false)

    fun buildContinuePrompt(
        c: PromptCharacter,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String? = null,
        qc: QuickChar? = null,
        quickCharacters: List<QuickChar> = emptyList(),
        memory: String? = null,
        world: WorldInjections? = null,
        macro: MacroContext? = null,
    ): List<ChatTurn> = buildNormal(c, "", history, config, lorebook, qc, quickCharacters, memory, world, macro, continueMode = true)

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

    private fun buildGroup(
        members: List<PromptCharacter>,
        selected: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        lorebook: String?,
        memory: String?,
        world: WorldInjections?,
        macro: MacroContext?,
        continueMode: Boolean,
    ): List<ChatTurn> {
        val em = macroFor(selected, config, macro)
        val expand = config.macroEngineEnabled
        val ud = resolveUserDescription(selected, config, em, expand)
        val x = Extras(
            charBlock = members.joinToString("\n\n---\n\n") { buildCharBlock(it, macro = em, expand = expand) },
            groupInstruction = groupInstruction(members, selected),
            lorebook = lorebook,
            memory = memory,
            world = world,
        )
        val layoutPrompt = if (config.promptLayout.enabled) {
            buildWithLayout(
                selected, userMessage, history, config, lorebook, null, emptyList(), memory, world, em, true,
                continueMode, groupMembers = members,
            )
        } else null
        val base = if (layoutPrompt != null) {
            layoutPrompt.turns
        } else {
            val out = mutableListOf(systemFor(config, selected, ud, x, em, expand))
            out += groupHistory(members, history, config)
            out += if (continueMode) {
                ChatTurn("user", "[Continue your previous reply as ${selected.name} exactly where it left off. Do not repeat any earlier text.]")
            } else {
                ChatTurn("user", userMessage)
            }
            out
        }
        return finishPrompt(
            base, config, selected, ud, x, world, em,
            postTurns = layoutPrompt?.post.orEmpty(),
            historyStart = layoutPrompt?.historyStart,
        )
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
        macro: MacroContext? = null,
    ): List<ChatTurn> = buildGroup(members, selected, userMessage, history, config, lorebook, memory, world, macro, continueMode = false)

    fun buildGroupContinuePrompt(
        members: List<PromptCharacter>,
        selected: PromptCharacter,
        history: List<PromptMessage>,
        config: PromptConfig,
        memory: String? = null,
        world: WorldInjections? = null,
        macro: MacroContext? = null,
    ): List<ChatTurn> = buildGroup(members, selected, "", history, config, null, memory, world, macro, continueMode = true)

    fun buildQuickCharacterPrompt(
        qc: QuickChar,
        parent: PromptCharacter,
        userMessage: String,
        history: List<PromptMessage>,
        config: PromptConfig,
        continueMode: Boolean = false,
        quickCharacters: List<QuickChar> = emptyList(),
        world: WorldInjections? = null,
        macro: MacroContext? = null,
    ): List<ChatTurn> {
        val trimmed = historyWithoutLatestUserTurn(history, userMessage)
        val qcConfig = config.with("prefix" to config.quickCharacterPrompt)
        return if (continueMode) {
            buildContinuePrompt(parent, trimmed, qcConfig, null, qc, quickCharacters, world = world, macro = macro)
        } else {
            buildPrompt(parent, userMessage, trimmed, qcConfig, null, qc, quickCharacters, world = world, macro = macro)
        }
    }
}
