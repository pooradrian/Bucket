package com.bucket.prompt

import com.bucket.data.worldinfo.SelectiveLogic
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldEntry
import com.bucket.data.worldinfo.WorldInfoChatState
import com.bucket.data.worldinfo.WorldInfoSettings
import com.bucket.data.worldinfo.entryKey
import java.util.Locale
import kotlin.random.Random

data class WorldScanInput(
    val history: List<PromptMessage>,
    val userMessage: String,
    val books: List<WorldBook>,
    val settings: WorldInfoSettings,
    val chatState: WorldInfoChatState,
    val charName: String,
    val userName: String,
    val seed: Long,
    val macroContext: MacroContext? = null,
)

data class WorldScanEntryResult(
    val bookId: String,
    val entry: WorldEntry,
    val activated: Boolean,
    val reason: String,
    val tokens: Int,
    val matchedKeys: List<String> = emptyList(),
    val recursionDepth: Int = 0,
)

data class WorldScanResult(
    val activated: List<WorldScanEntryResult>,
    val trace: List<WorldScanEntryResult>,
    val lastFired: Map<String, Int>,
)

object WorldInfoScanner {
    private data class FlatEntry(
        val bookIndex: Int,
        val bookId: String,
        val entryIndex: Int,
        val entry: WorldEntry,
    ) {
        val key: String = entryKey(bookId, entry.uid)
        val groups: List<String> = entry.group.split(GROUP_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private data class Candidate(
        val flat: FlatEntry,
        val reason: String,
        val matchedKeys: List<String>,
        val primaryMatches: Int,
        val secondaryMatches: Int,
        val stickyActive: Boolean,
        var eligible: Boolean = true,
    ) {
        fun score(): Int {
            val e = flat.entry
            if (primaryMatches == 0) return 0
            if (e.selective && e.secondaryKeys.isNotEmpty()) {
                return when (e.selectiveLogic) {
                    SelectiveLogic.AndAny -> primaryMatches + secondaryMatches
                    SelectiveLogic.AndAll -> if (secondaryMatches == e.secondaryKeys.size) primaryMatches + secondaryMatches else primaryMatches
                    else -> primaryMatches
                }
            }
            return primaryMatches
        }
    }

    private val GROUP_SPLIT = Regex(",\\s*")

    private fun priority(a: FlatEntry, b: FlatEntry): Int {
        val byOrder = b.entry.order.compareTo(a.entry.order)
        if (byOrder != 0) return byOrder
        val byBook = a.bookIndex.compareTo(b.bookIndex)
        if (byBook != 0) return byBook
        return a.entryIndex.compareTo(b.entryIndex)
    }

    fun scan(input: WorldScanInput): WorldScanResult {
        val settings = input.settings
        if (!settings.enabled) {
            return WorldScanResult(emptyList(), emptyList(), input.chatState.lastFired)
        }
        val chatState = input.chatState
        // chatState.turn counts completed replies; this scan decides the activation state of reply turn+1.
        val turn = chatState.turn + 1
        val flat = buildList {
            input.books.forEachIndexed { bi, book ->
                book.entries.forEachIndexed { ei, entry -> add(FlatEntry(bi, book.id, ei, entry)) }
            }
        }
        val tokenCache = HashMap<String, Int>()
        fun tokensOf(flatEntry: FlatEntry): Int = tokenCache.getOrPut(flatEntry.key) {
            val macro = input.macroContext
            val expanded = if (macro != null) MacroEngine.expand(flatEntry.entry.content, macro.copyForReadonly())
            else WorldInfoPrompt.expandMinimalMacros(flatEntry.entry.content, input.charName, input.userName)
            PromptEngine.estimateTokens(expanded)
        }

        val trace = LinkedHashMap<String, WorldScanEntryResult>()
        for (f in flat) {
            val reason = when {
                f.bookId in chatState.disabledBooks -> "book disabled"
                f.key in chatState.disabledEntries -> "entry disabled"
                f.entry.disabled -> "disabled"
                else -> null
            }
            if (reason != null) {
                trace[f.key] = WorldScanEntryResult(f.bookId, f.entry, false, reason, tokensOf(f))
            }
        }

        val scanMessages = buildList {
            input.history.forEach { add(it.content.trim()) }
            if (input.userMessage.isNotEmpty()) {
                val last = input.history.lastOrNull()
                if (last == null || last.role != "user" || last.content != input.userMessage) add(input.userMessage.trim())
            }
        }
        val depthCache = HashMap<Int, String>()
        fun baseText(depth: Int): String {
            val d = depth.coerceIn(0, 1000)
            if (d == 0) return ""
            return depthCache.getOrPut(d) {
                scanMessages.takeLast(d).joinToString("\n\u0001")
            }
        }

        val activated = LinkedHashMap<String, Candidate>()
        val failedProbability = HashSet<String>()
        val budgetSkipped = HashSet<String>()
        val keepFired = HashSet<String>()
        var recurseText = ""
        var budgetOverflowed = false
        var totalTokens = 0
        val maxSteps = settings.maxRecursionSteps.coerceAtLeast(0)
        var step = 0

        fun record(c: Candidate, activatedFlag: Boolean, reason: String, depth: Int) {
            val f = c.flat
            trace[f.key] = WorldScanEntryResult(
                bookId = f.bookId,
                entry = f.entry,
                activated = activatedFlag,
                reason = reason,
                tokens = tokensOf(f),
                matchedKeys = c.matchedKeys,
                recursionDepth = depth,
            )
        }

        while (true) {
            val candidates = mutableListOf<Candidate>()
            for (f in flat) {
                if (f.key in activated || f.key in failedProbability || f.key in budgetSkipped) continue
                if (f.key in trace && trace[f.key]?.activated == false) {
                    val priorReason = trace[f.key]?.reason
                    if (priorReason in STATIC_REASONS) continue
                }
                val e = f.entry
                val firedAt = chatState.lastFired[f.key]
                val delta = firedAt?.let { turn - it }
                val stickyActive = e.sticky > 0 && delta != null && delta in 1..e.sticky
                val cooldownActive = e.cooldown > 0 && delta != null && delta > e.sticky && delta <= e.sticky + e.cooldown

                if (e.delay > 0 && turn < e.delay) {
                    if (step == 0) trace[f.key] = WorldScanEntryResult(f.bookId, e, false, "delay", tokensOf(f))
                    continue
                }
                if (cooldownActive && !stickyActive) {
                    if (step == 0) trace[f.key] = WorldScanEntryResult(f.bookId, e, false, "cooldown", tokensOf(f))
                    continue
                }
                if (e.delayUntilRecursion > 0 && !stickyActive) {
                    if (step == 0 || e.delayUntilRecursion > step) continue
                }
                if (step > 0 && e.excludeRecursion && !stickyActive) {
                    trace[f.key] = WorldScanEntryResult(f.bookId, e, false, "excluded from recursion", tokensOf(f))
                    continue
                }

                if (e.constant) {
                    val c = Candidate(f, "constant", emptyList(), 0, 0, stickyActive)
                    if (stickyActive) keepFired += f.key
                    candidates += c
                    continue
                }
                if (stickyActive) {
                    val c = Candidate(f, "sticky", emptyList(), 0, 0, true)
                    keepFired += f.key
                    candidates += c
                    continue
                }
                if (e.keys.isEmpty()) {
                    if (step == 0) trace[f.key] = WorldScanEntryResult(f.bookId, e, false, "no keys", tokensOf(f))
                    continue
                }

                val depth = e.scanDepth ?: settings.scanDepth
                val base = baseText(depth)
                val text = if (step > 0 && recurseText.isNotEmpty()) "$base\n\u0001$recurseText" else base
                val caseSensitive = e.caseSensitive ?: settings.caseSensitive
                val wholeWords = e.matchWholeWords ?: settings.matchWholeWords
                val primary = matchKeys(text, e.keys, caseSensitive, wholeWords)
                if (primary.isEmpty()) continue
                val hasSecondary = e.selective && e.secondaryKeys.isNotEmpty()
                val secondary = if (hasSecondary) matchKeys(text, e.secondaryKeys, caseSensitive, wholeWords) else emptyList()
                val passes = if (!hasSecondary) {
                    true
                } else {
                    when (e.selectiveLogic) {
                        SelectiveLogic.AndAny -> secondary.isNotEmpty()
                        SelectiveLogic.NotAll -> secondary.size < e.secondaryKeys.size
                        SelectiveLogic.NotAny -> secondary.isEmpty()
                        SelectiveLogic.AndAll -> secondary.size == e.secondaryKeys.size
                    }
                }
                if (!passes) continue
                candidates += Candidate(
                    flat = f,
                    reason = if (step == 0) "keyword" else "recursion",
                    matchedKeys = primary + secondary,
                    primaryMatches = primary.size,
                    secondaryMatches = secondary.size,
                    stickyActive = false,
                )
            }

            applyInclusionGroups(candidates, activated, input.seed, turn, step)
            for (c in candidates) {
                if (!c.eligible) record(c, false, "group lost", step)
            }
            candidates.removeAll { !it.eligible }

            val passedProbability = mutableListOf<Candidate>()
            for (c in candidates) {
                val e = c.flat.entry
                val pass = when {
                    c.stickyActive -> true
                    !e.useProbability || e.probability >= 100 -> true
                    e.probability <= 0 -> false
                    else -> Random(entrySeed(input.seed, c.flat.bookId, e.uid, turn)).nextInt(100) < e.probability
                }
                if (pass) {
                    passedProbability += c
                } else {
                    failedProbability += c.flat.key
                    record(c, false, "probability", step)
                }
            }

            val ordered = passedProbability.sortedWith { a, b -> priority(a.flat, b.flat) }
            val newlyActivated = mutableListOf<Candidate>()
            for (c in ordered) {
                val tokens = tokensOf(c.flat)
                if (settings.budgetTokens > 0 && totalTokens + tokens > settings.budgetTokens) {
                    budgetSkipped += c.flat.key
                    budgetOverflowed = true
                    record(c, false, "budget", step)
                    continue
                }
                totalTokens += tokens
                activated[c.flat.key] = c
                newlyActivated += c
                record(c, true, c.reason, step)
            }

            if (step >= maxSteps) break
            if (budgetOverflowed) break
            val nextStep = step + 1
            val frontier = newlyActivated.filter { !it.flat.entry.preventRecursion }
            if (frontier.isNotEmpty()) {
                val text = frontier.joinToString("\n") {
                    WorldInfoPrompt.expandMinimalMacros(it.flat.entry.content, input.charName, input.userName)
                }
                if (text.isNotEmpty()) recurseText = if (recurseText.isEmpty()) text else "$recurseText\n$text"
            }
            val hasPendingDelayed = flat.any { f ->
                val e = f.entry
                if (f.key in activated || f.key in failedProbability || f.key in budgetSkipped) return@any false
                if (f.bookId in chatState.disabledBooks || f.key in chatState.disabledEntries || e.disabled) return@any false
                if (e.excludeRecursion) return@any false
                if (e.delayUntilRecursion <= step || e.delayUntilRecursion > maxSteps) return@any false
                e.constant || e.keys.isNotEmpty()
            }
            if (frontier.isEmpty() && !hasPendingDelayed) break
            step = nextStep
        }

        for (f in flat) {
            if (trace.containsKey(f.key)) continue
            val e = f.entry
            val firedAt = chatState.lastFired[f.key]
            val delta = firedAt?.let { turn - it }
            val stickyActive = e.sticky > 0 && delta != null && delta in 1..e.sticky
            val cooldownActive = e.cooldown > 0 && delta != null && delta > e.sticky && delta <= e.sticky + e.cooldown
            val reason = when {
                e.delay > 0 && turn < e.delay -> "delay"
                cooldownActive && !stickyActive -> "cooldown"
                e.delayUntilRecursion > maxSteps && !stickyActive -> "delayed until recursion"
                e.keys.isEmpty() && !e.constant && !stickyActive -> "no keys"
                else -> "not matched"
            }
            trace[f.key] = WorldScanEntryResult(f.bookId, e, false, reason, tokensOf(f))
        }

        val nextLastFired = LinkedHashMap<String, Int>()
        val globalMaxWindow = flat.maxOfOrNull { (it.entry.sticky.coerceAtLeast(0) + it.entry.cooldown.coerceAtLeast(0)) } ?: 0
        val flatByKey = flat.associateBy { it.key }
        val firedMap = HashMap(chatState.lastFired)
        for (key in activated.keys) {
            if (key !in keepFired) firedMap[key] = turn
        }
        for ((key, fired) in firedMap) {
            val f = flatByKey[key]
            val delta = turn - fired
            if (f != null) {
                val window = f.entry.sticky.coerceAtLeast(0) + f.entry.cooldown.coerceAtLeast(0)
                if (window > 0 && delta in 0..window && (key in activated || delta >= 1)) nextLastFired[key] = fired
            } else if (globalMaxWindow > 0 && delta in 0..globalMaxWindow) {
                nextLastFired[key] = fired
            }
        }

        val flatOrder = flat.withIndex().associate { (i, f) -> f.key to i }
        val activatedOrdered = activated.values.sortedWith { a, b -> priority(a.flat, b.flat) }
        return WorldScanResult(
            activated = activatedOrdered.map { trace.getValue(it.flat.key) },
            trace = trace.values.sortedBy { flatOrder[entryKey(it.bookId, it.entry.uid)] ?: Int.MAX_VALUE },
            lastFired = nextLastFired,
        )
    }

    private val STATIC_REASONS = setOf("book disabled", "entry disabled", "disabled", "delay", "cooldown", "no keys")

    private fun applyInclusionGroups(
        candidates: MutableList<Candidate>,
        activated: Map<String, Candidate>,
        seed: Long,
        turn: Int,
        step: Int,
    ) {
        val groupOrder = candidates.flatMap { it.flat.groups }.distinct()
        for (group in groupOrder) {
            val members = candidates.filter { it.eligible && group in it.flat.groups }
            if (members.size <= 1 && members.none { m -> activated.values.any { group in it.flat.groups } }) continue
            val activeMember = activated.values.any { group in it.flat.groups }
            if (activeMember) {
                members.forEach { it.eligible = false }
                continue
            }
            if (members.size <= 1) continue
            val stickies = members.filter { it.stickyActive }
            if (stickies.isNotEmpty()) {
                members.filter { !it.stickyActive }.forEach { it.eligible = false }
                continue
            }
            if (members.any { it.flat.entry.useGroupScoring == true }) {
                val maxScore = members.maxOf { it.score() }
                members.filter { it.flat.entry.useGroupScoring == true && it.score() < maxScore }
                    .forEach { it.eligible = false }
            }
            val remaining = candidates.filter { it.eligible && group in it.flat.groups }
            if (remaining.size <= 1) continue
            val prios = remaining.filter { it.flat.entry.groupOverride }
                .sortedWith { a, b -> priority(a.flat, b.flat) }
            if (prios.isNotEmpty()) {
                val winner = prios.first()
                remaining.filter { it !== winner }.forEach { it.eligible = false }
                continue
            }
            val weights = remaining.map { it.flat.entry.groupWeight.coerceAtLeast(1) }
            val total = weights.sum()
            val roll = Random(groupSeed(seed, group, turn, step)).nextInt(total)
            var acc = 0
            var winnerIndex = remaining.lastIndex
            for (i in remaining.indices) {
                acc += weights[i]
                if (roll < acc) {
                    winnerIndex = i
                    break
                }
            }
            remaining.forEachIndexed { i, c -> if (i != winnerIndex) c.eligible = false }
        }
    }

    private fun entrySeed(seed: Long, bookId: String, uid: Int, turn: Int): Long {
        var h = seed
        h = h * 31 + bookId.hashCode()
        h = h * 31 + uid
        h = h * 31 + turn
        return h
    }

    private fun groupSeed(seed: Long, group: String, turn: Int, step: Int): Long {
        var h = seed
        h = h * 31 + group.hashCode()
        h = h * 31 + turn
        h = h * 31 + step
        return h
    }

    fun matchKeys(text: String, keys: List<String>, caseSensitive: Boolean, wholeWords: Boolean): List<String> =
        keys.map { it.trim() }.filter { it.isNotEmpty() && matchesKeyword(text, it, caseSensitive, wholeWords) }

    fun matchesKeyword(text: String, key: String, caseSensitive: Boolean, wholeWords: Boolean): Boolean {
        if (key.isEmpty()) return false
        if (key.startsWith("/") && key.lastIndexOf('/') > 0) {
            return try {
                RegexEngine.compile(key).pattern.matcher(text).find()
            } catch (_: Exception) {
                false
            }
        }
        val haystack = if (caseSensitive) text else text.lowercase(Locale.ROOT)
        val needle = if (caseSensitive) key else key.lowercase(Locale.ROOT)
        if (!wholeWords) return haystack.contains(needle)
        if (needle.any { it.isWhitespace() }) return haystack.contains(needle)
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            val end = idx + needle.length
            val beforeOk = idx == 0 || !isWordChar(haystack[idx - 1])
            val afterOk = end == haystack.length || !isWordChar(haystack[end])
            if (beforeOk && afterOk) return true
            idx = haystack.indexOf(needle, idx + 1)
        }
        return false
    }

    private fun isWordChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
}
