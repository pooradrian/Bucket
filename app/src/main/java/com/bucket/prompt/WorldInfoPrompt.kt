package com.bucket.prompt

import com.bucket.data.worldinfo.WorldEntry
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.WorldRole

data class WorldInjection(
    val position: WorldPosition,
    val depth: Int,
    val role: WorldRole,
    val content: String,
    val order: Int,
    val bookId: String,
    val uid: Int,
)

data class WorldInjections(
    val entries: List<WorldInjection> = emptyList(),
    val outlets: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = entries.isEmpty() && outlets.isEmpty()
}

object WorldInfoPrompt {
    private val NEWLINE = Regex("(?i)\\{\\{newline\\}\\}")
    private val TRIM = Regex("(?i)(?:\\r?\\n)*\\{\\{trim\\}\\}(?:\\r?\\n)*")
    private val OUTLET = Regex("(?i)\\{\\{outlet::(.+?)\\}\\}")
    private val CHAR = Regex("(?i)\\{\\{char\\}\\}")
    private val USER = Regex("(?i)\\{\\{user\\}\\}")
    private val ORIGINAL = Regex("(?i)\\{\\{original\\}\\}")

    fun replaceOutlets(text: String, outlets: Map<String, String>): String {
        if (!text.contains("{{outlet::", ignoreCase = true)) return text
        return OUTLET.replace(text) { m -> outlets[m.groupValues[1].trim()].orEmpty() }
    }

    fun expandMinimalMacros(
        text: String,
        charName: String,
        userName: String,
        outlets: Map<String, String> = emptyMap(),
        original: String? = null,
    ): String {
        if (text.isEmpty()) return ""
        var out = NEWLINE.replace(text) { "\n" }
        out = TRIM.replace(out) { "" }
        out = replaceOutlets(out, outlets)
        out = CHAR.replace(out) { charName }
        out = USER.replace(out) { userName }
        if (original != null) out = ORIGINAL.replace(out) { original }
        return out
    }

    private fun renderContent(
        entry: WorldEntry,
        charName: String,
        userName: String,
        outlets: Map<String, String>,
        scripts: List<RegexScript>,
        original: String?,
        macro: MacroContext? = null,
    ): String {
        var content = if (macro != null) MacroEngine.expand(entry.content, macro.withOutlets(outlets))
        else expandMinimalMacros(entry.content, charName, userName, outlets, original)
        if (scripts.isNotEmpty() && content.isNotEmpty()) {
            val depth = if (entry.position == WorldPosition.AtDepth) entry.depth else 0
            content = RegexEngine.apply(content, scripts, RegexPlacement.WorldInfo, depth, RegexMode.PromptRender)
        }
        return content
    }

    fun prepareEntry(
        bookId: String,
        entry: WorldEntry,
        charName: String,
        userName: String,
        outlets: Map<String, String> = emptyMap(),
        scripts: List<RegexScript> = emptyList(),
        original: String? = null,
        macro: MacroContext? = null,
    ): WorldInjection? {
        val content = renderContent(entry, charName, userName, outlets, scripts, original, macro)
        if (content.isEmpty()) return null
        return WorldInjection(
            position = entry.position,
            depth = entry.depth,
            role = entry.role,
            content = content,
            order = entry.order,
            bookId = bookId,
            uid = entry.uid,
        )
    }

    fun prepareInjections(
        activated: List<Pair<String, WorldEntry>>,
        charName: String,
        userName: String,
        scripts: List<RegexScript> = emptyList(),
        macro: MacroContext? = null,
    ): WorldInjections {
        if (activated.isEmpty()) return WorldInjections()
        val outletEntries = activated.filter { it.second.position == WorldPosition.Outlet }
            .sortedWith(compareBy({ it.second.order }, { it.second.uid }, { it.first }))
        val outletLists = LinkedHashMap<String, MutableList<String>>()
        for ((_, entry) in outletEntries) {
            val name = entry.outlet().trim()
            if (name.isEmpty()) continue
            val content = renderContent(entry, charName, userName, emptyMap(), scripts, null, macro)
            if (content.isNotEmpty()) outletLists.getOrPut(name) { mutableListOf() } += content
        }
        val outlets = outletLists.mapValues { (_, list) -> list.joinToString("\n") }
        val entries = activated.mapNotNull { (bookId, entry) ->
            if (entry.position == WorldPosition.Outlet) return@mapNotNull null
            val content = renderContent(entry, charName, userName, outlets, scripts, null, macro)
            if (content.isEmpty()) return@mapNotNull null
            WorldInjection(
                position = entry.position,
                depth = entry.depth,
                role = entry.role,
                content = content,
                order = entry.order,
                bookId = bookId,
                uid = entry.uid,
            )
        }
        return WorldInjections(entries, outlets)
    }
}
