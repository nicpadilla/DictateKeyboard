package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate

/** Recent explicit choices only. No sentence text, no disk storage and no new candidates. */
internal class StripChoices {
    private class Choice(val word: String, val repeated: Boolean)
    private val picks = object : LinkedHashMap<String, Choice>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Choice>) = size > 128
    }

    @Synchronized
    fun picked(typed: String, selected: String) {
        val key = typed.lowercase()
        val word = selected.lowercase()
        if (!canLearn(key) || !canLearn(word)) return
        val old = picks.remove(key)
        if (key == word) return
        picks[key] = Choice(word, repeated = old?.word == word)
    }

    private fun canLearn(word: String) = word.length in 2..24 && word.all { it in 'a'..'z' } &&
        !AutoCommitGate.isTaboo(word) && !OffensiveWords.neverOffered(word)

    @Synchronized
    fun preferred(typed: String): String? = picks[typed.lowercase()]?.takeIf { it.repeated }?.word

    @Synchronized
    fun clear() = picks.clear()
}

/**
 * Promote just one alternative, keeping the typed word and Space's choice in their slots. A repeated
 * pick wins over a familiar pair. Otherwise require strong evidence from the text after the cursor.
 */
internal fun rankAlternatives(
    strip: List<SuggestionCandidate>,
    typed: String,
    preferred: String?,
    history: (String) -> Int,
    following: (String) -> Long,
): List<SuggestionCandidate> {
    val alternatives = strip.indices.filter { i ->
        val candidate = strip[i]
        !candidate.isEligibleForAutoCommit && !candidate.text.toString().equals(typed, true) &&
            candidate.text.all { it.isLetter() || it == '\'' }
    }
    if (alternatives.size < 2) return strip
    val first = alternatives.first()
    fun key(i: Int) = strip[i].text.toString().lowercase()
    val best = alternatives.firstOrNull { key(it) == preferred } ?: run {
        val familiar = alternatives.maxBy { history(key(it)) }
        if (history(key(familiar)) >= maxOf(2, history(key(first)) + 1)) {
            familiar
        } else {
            val fit = alternatives.maxBy { following(key(it)) }
            if (following(key(fit)) < maxOf(10L, 5L * following(key(first)))) return strip
            fit
        }
    }
    if (best == first) return strip
    val ranked = strip.toMutableList()
    var previous = first
    for (i in alternatives.drop(1)) {
        ranked[i] = strip[previous]
        if (i == best) break
        previous = i
    }
    ranked[first] = strip[best]
    return ranked
}
