package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only confirmed pairs survive a restart. One-off edits stay in memory. */
internal class StripChoices(
    saved: Map<String, String> = emptyMap(),
    private val save: (Map<String, String>) -> Unit = {},
) {
    private val pending = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > LIMIT
    }
    private val confirmed = MutableStateFlow(saved.filter { (k, v) -> canLearn(k) && canLearn(v) && k != v }
        .entries.toList().takeLast(LIMIT).associate { it.key to it.value })
    val entries = confirmed.asStateFlow()

    private fun publish(words: Map<String, String>) {
        if (words == confirmed.value) return
        save(words)
        confirmed.value = words
    }

    @Synchronized
    fun picked(typed: String, selected: String) {
        val key = typed.lowercase()
        val word = selected.lowercase()
        if (!canLearn(key) || !canLearn(word)) return
        val old = pending.remove(key)
        if (key == word) {
            forget(key)
        } else if (old == word || confirmed.value[key] == word) {
            val updated = LinkedHashMap(confirmed.value)
            updated[key] = word
            if (updated.size > LIMIT) updated.remove(updated.keys.first())
            publish(updated)
        } else {
            pending[key] = word
        }
    }

    private fun canLearn(word: String) = word.length in 2..24 && word.all { it in 'a'..'z' } &&
        !AutoCommitGate.isTaboo(word) && !OffensiveWords.neverOffered(word)

    fun preferred(typed: String): String? = confirmed.value[typed.lowercase()]

    @Synchronized
    fun forget(key: String) {
        pending.remove(key)
        publish(confirmed.value - key)
    }

    @Synchronized
    fun forgetWord(word: String) {
        val key = word.lowercase()
        pending.entries.removeAll { it.key == key || it.value == key }
        publish(confirmed.value.filter { it.key != key && it.value != key })
    }

    @Synchronized
    fun clear() {
        pending.clear()
        publish(emptyMap())
    }

    private companion object {
        const val LIMIT = 128
    }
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
