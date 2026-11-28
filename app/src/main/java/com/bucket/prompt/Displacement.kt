package com.bucket.prompt

sealed interface DisplacementRule {
    data class Remove(val word: String) : DisplacementRule
    data class Replace(val word: String, val replacements: List<String>) : DisplacementRule
    data class Swap(val a: String, val b: String) : DisplacementRule
}

object Displacement {
    fun parse(raw: String): List<DisplacementRule> {
        val rules = mutableListOf<DisplacementRule>()
        for (line in raw.split("\n")) {
            val noComment = PromptEngine.jsTrim(line.split("//")[0])
            if (noComment.isEmpty()) continue
            if (noComment.contains("<=>")) {
                val parts = noComment.split("<=>")
                val lhs = PromptEngine.jsTrim(parts[0])
                val b = PromptEngine.jsTrim(parts.drop(1).joinToString("<=>"))
                if (lhs.isNotEmpty() && b.isNotEmpty()) rules += DisplacementRule.Swap(lhs, b)
                continue
            }
            if (noComment.contains("=>")) {
                val parts = noComment.split("=>")
                val word = PromptEngine.jsTrim(parts[0])
                if (word.isEmpty()) continue
                val rhs = PromptEngine.jsTrim(parts.drop(1).joinToString("=>"))
                val replacements = if (rhs == "") listOf(" ") else rhs.split("~").map(PromptEngine::jsTrim)
                rules += DisplacementRule.Replace(word, replacements)
                continue
            }
            rules += DisplacementRule.Remove(noComment)
        }
        return rules
    }

    /** StrictMath.sin is fdlibm, like V8's Math.sin. */
    private fun stablePick(seed: Long, ruleIdx: Int, occIdx: Int, count: Int): Int {
        val x = StrictMath.sin(seed * 12.9898 + ruleIdx * 78.233 + occIdx * 37.719) * 43758.5453
        return (Math.abs(Math.floor(x)) % count).toInt()
    }

    /** JS (non-unicode) `\b`: word chars are ASCII [A-Za-z0-9_] only. */
    private const val B = "(?:(?<=[A-Za-z0-9_])(?![A-Za-z0-9_])|(?<![A-Za-z0-9_])(?=[A-Za-z0-9_]))"

    private fun wordRegex(inner: String) =
        Regex(B + inner + B, setOf(RegexOption.IGNORE_CASE))

    fun apply(text: String, rules: List<DisplacementRule>, seed: Long = 0): String {
        var result = text
        rules.forEachIndexed { ruleIdx, rule ->
            result = when (rule) {
                is DisplacementRule.Swap -> {
                    val re = wordRegex("(?:" + Regex.escape(rule.a) + "|" + Regex.escape(rule.b) + ")")
                    re.replace(result) { m -> if (jsLower(m.value) == jsLower(rule.a)) rule.b else rule.a }
                }
                is DisplacementRule.Replace -> {
                    var occ = 0
                    wordRegex(Regex.escape(rule.word)).replace(result) {
                        if (rule.replacements.size == 1) rule.replacements[0]
                        else rule.replacements[stablePick(seed, ruleIdx, occ++, rule.replacements.size)]
                    }
                }
                is DisplacementRule.Remove -> wordRegex(Regex.escape(rule.word)).replace(result, "")
            }
        }
        return result
    }

    private fun jsLower(s: String) = s.lowercase()
}
