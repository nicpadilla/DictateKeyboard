package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only confirmed pairs survive a restart. One-off edits stay in memory. */
internal class StripChoices(
    saved: Map<String, String> = emptyMap(),
    automatic: Set<String> = emptySet(),
    manualOnly: Set<String> = emptySet(),
    private val save: (Map<String, String>, Set<String>, Set<String>) -> Unit = { _, _, _ -> },
) {
    private val pending = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > LIMIT
    }
    private val confirmed = MutableStateFlow(saved.filter { (k, v) -> canLearn(k) && canLearn(v) && k != v }
        .entries.toList().takeLast(LIMIT).associate { it.key to it.value })
    val entries = confirmed.asStateFlow()

    private val restricted = MutableStateFlow(manualOnly.intersect(confirmed.value.keys))
    val suggestionOnly = restricted.asStateFlow()
    private val trusted = MutableStateFlow(automatic.intersect(confirmed.value.keys) - restricted.value)
    val automaticKeys = trusted.asStateFlow()

    private fun publish(
        words: Map<String, String>,
        eligible: Set<String> = trusted.value,
        manual: Set<String> = restricted.value,
    ) {
        val blocked = manual.intersect(words.keys)
        val keys = eligible.intersect(words.keys) - blocked
        if (words == confirmed.value && keys == trusted.value && blocked == restricted.value) return
        save(words, keys, blocked)
        restricted.value = blocked
        trusted.value = keys
        confirmed.value = words
    }

    /** A deliberate choice beats any number of later taps. Re-enabling still requires a fresh confirmation. */
    @Synchronized
    fun setSuggestionOnly(typed: String, selected: String, enabled: Boolean) {
        val key = typed.lowercase()
        if (confirmed.value[key] != selected.lowercase()) return
        publish(confirmed.value, manual = if (enabled) restricted.value + key else restricted.value - key)
    }

    @Synchronized
    fun isSuggestionOnly(typed: String, selected: String): Boolean {
        if (restricted.value.isEmpty()) return false
        val key = typed.lowercase()
        return key in restricted.value && confirmed.value[key].equals(selected, ignoreCase = true)
    }

    @Synchronized
    fun picked(typed: String, selected: String) {
        val key = typed.lowercase()
        val word = selected.lowercase()
        if (!canLearn(key) || !canLearn(word)) return
        val old = pending.remove(key)
        if (key == word) {
            // Keeping the original rejects the automatic change but leaves the saved spelling available.
            if (key in confirmed.value) publish(confirmed.value, manual = restricted.value + key)
        } else if (old == word || confirmed.value[key] == word) {
            val updated = LinkedHashMap(confirmed.value)
            updated[key] = word
            if (updated.size > LIMIT) updated.remove(updated.keys.first())
            // Two matching choices rank an offer. Only a third can make it automatic.
            publish(updated, if (confirmed.value[key] == word) trusted.value + key else trusted.value - key)
        } else {
            // A conflicting pick immediately withdraws the old permission to change the word.
            if (key in confirmed.value) publish(confirmed.value - key)
            pending[key] = word
        }
    }

    private fun canLearn(word: String) = word.length in 2..24 && word.all { it in 'a'..'z' } &&
        !AutoCommitGate.isTaboo(word) && !OffensiveWords.neverOffered(word)

    @Synchronized
    fun automatic(typed: String): String? {
        val key = typed.lowercase()
        val word = confirmed.value[key] ?: return null
        if (key !in trusted.value || key.length < 4 || word.length < 4 || word.startsWith(key) ||
            key.startsWith(word) || spellingDistance(key, word) > minOf(3, key.length / 3)
        ) return null
        return word
    }

    fun preferred(typed: String): String? = confirmed.value[typed.lowercase()]

    @Synchronized
    fun forget(key: String) {
        pending.remove(key)
        publish(confirmed.value - key)
    }

    fun forgetWord(word: String) = forgetWords(listOf(word))

    @Synchronized
    fun forgetWords(words: Collection<String>) {
        val keys = words.mapTo(HashSet()) { it.lowercase() }
        pending.entries.removeAll { it.key in keys || it.value in keys }
        publish(confirmed.value.filter { it.key !in keys && it.value !in keys })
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
