package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate

/**
 * The learned pairs that begin with one word. Keep their spelling for display and use the same
 * keys for prediction after a space and completion after the first few letters.
 */
internal class LearnedContinuations(
    private val pairs: Map<String, Int>,
    private val previous: String,
    private val language: String,
) {
    class Word(
        val key: String,
        val spelling: String,
        val count: Int,
        private val most: Int = count,
    ) {
        fun add(text: String, times: Int) = Word(
            key, if (times > most) text else spelling, count + times, maxOf(most, times),
        )
    }

    private val byKey: Map<String, Word>
    val ranked: List<Word>

    init {
        val prefix = "$previous "
        val matches = LinkedHashMap<String, Word>()
        for ((pair, count) in pairs) {
            if (!pair.startsWith(prefix) || count <= 0) continue
            val text = pair.substring(prefix.length)
            if (text.isBlank()) continue
            val word = if (language == "en") text.replace('’', '\'') else text
            // Only English looks up different cases and apostrophe styles together here. Elsewhere
            // the exact spelling can distinguish a proper noun or two words that differ by an accent.
            val key = if (language == "en") word.lowercase() else word
            matches[key] = matches[key]?.add(word, count) ?: Word(key, word, count)
        }
        byKey = matches
        ranked = matches.values.filter { it.count >= WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS }
            .sortedByDescending { it.count }
    }

    operator fun get(key: String) = byKey[key]

    /** With one letter, only keep a prediction from the first three places after Space. */
    fun completing(prefix: String): Word? {
        if (prefix.isEmpty()) return null
        for ((i, word) in ranked.withIndex()) {
            if (prefix.length == 1 && i >= 3) break
            val key = word.key
            if (key.length > prefix.length && key.startsWith(prefix) &&
                key.all { it.isLetter() || it == '\'' } && !AutoCommitGate.isTaboo(key)
            ) return word
        }
        return null
    }

    fun matches(source: Map<String, Int>, before: String, lang: String) =
        source === pairs && previous == before && language == lang
}

/** Keep the first two choices after one letter or a saved pick. Otherwise let [rankAlternatives] promote the offer. */
internal fun withLearnedCompletion(
    strip: List<SuggestionCandidate>,
    typed: String,
    offer: SuggestionCandidate,
    preferred: String? = null,
): List<SuggestionCandidate> {
    if (strip.isEmpty()) return withSlipAtSpace(strip, typed, offer)
    val at = strip.indexOfFirst { it.text.toString().equals(offer.text.toString(), ignoreCase = true) }
    if (at >= 0 && strip[at].isEligibleForAutoCommit) return strip
    if ((typed.length == 1 || preferred != null) && at !in 0..2) {
        val third = strip.getOrNull(2)
        if (third?.isEligibleForAutoCommit == true || third?.isLearned == true ||
            (preferred != null && third?.text?.toString().equals(preferred, ignoreCase = true)) ||
            third?.text?.toString().equals(typed, ignoreCase = true)
        ) return strip
        val rest = if (at < 0) strip else strip.filterIndexed { i, _ -> i != at }
        return withOffers(rest, typed, listOf(offer))
    }
    if (at < 0) return strip + offer
    return strip.toMutableList().apply { this[at] = offer }
}
