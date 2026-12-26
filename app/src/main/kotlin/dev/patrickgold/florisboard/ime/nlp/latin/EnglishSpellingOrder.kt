package dev.patrickgold.florisboard.ime.nlp.latin

import kotlin.math.ln

/** Rank Android's spelling suggestions. None of these choices change what Space writes. */
internal class EnglishSpellingOrder(
    private val typed: String,
    before: List<String>,
    private val chance: WordChance,
    private val sqDistance: (Char, Char) -> Float?,
    private val index: LowerIndex,
    private val title: Boolean,
    private val capitals: Boolean,
) {
    private val after = chance.after(before)

    // Common words in this position have an advantage. Keep a clear slip such as "gifst" → "gifts"
    // ahead of a more common word that happens to be close ("gift").
    fun score(word: String): Double = 0.6 * after(word) + when {
        typed.length == word.length && CorrectionReaders.isSwap(typed, word) -> 1.2
        typed.length == word.length && hitNearby(word) -> 0.6
        typed.length == word.length + 1 && doubled(word) -> 0.9
        else -> 0.0
    } + nameBonus(word)

    // An initial capital favors a name of the same length over an acronym like RSS.
    private fun nameBonus(word: String): Double =
        if (title && typed.length == word.length &&
            index.canonical[word] == word.replaceFirstChar { it.uppercaseChar() }
        ) 2.0 else 0.0

    /**
     * "Bankrupy" is closer to "bankrupt" than to "bankruptcy". Leave every one-edit match in
     * place and look farther only if they fit poorly and the spelling menu still has room.
     */
    fun fill(
        reading: CorrectionReaders.StringReading,
        prefix: TouchBeamDecoder.PrefixIndex?,
        maxCount: Int,
    ): List<String> {
        val near = reading.words
        if (reading.distance1Empty || prefix == null || near.size >= maxCount ||
            typed.length !in 4..CorrectionReaders.MAX_DISTANCE2_LEN || near.all(OffensiveWords::neverOffered)
        ) return near

        val evidence = SlipEvidence(typed, null, null, sqDistance)
        val closest = near.maxOf { fit(it, evidence) }
        if (closest > STRONG_MATCH) return near
        val floor = maxOf(MIN_FIT, closest - MAX_GAP)
        val alternatives = CorrectionReaders.distance2(typed, index.alphabet, prefix).mapNotNull { word ->
            if (word in near || !mayAdd(word)) return@mapNotNull null
            val score = fit(word, evidence)
            if (score >= floor) word to score else null
        }
        val best = alternatives.maxOfOrNull { it.second } ?: return near
        return near + alternatives.filter { it.second >= best - MAX_GAP }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(maxCount - near.size).map { it.first }
    }

    private fun mayAdd(word: String): Boolean {
        if (word.length < 3 || OffensiveWords.neverOffered(word)) return false
        val written = index.canonical[word] ?: word
        if (capitals || written == word) return true
        if (written.all { it.isUpperCase() }) return false
        return title || word.first() == typed.first()
    }

    // A second slip can shift the letters that follow. Align both spellings before comparing costs.
    private fun fit(word: String, evidence: SlipEvidence): Double {
        val name = !title && !capitals && (index.canonical[word] ?: word) != word
        val prior = ln((index.freq[word] ?: 0) + 1.0) + if (name) -1.2 else nameBonus(word)
        return prior + 0.8 * (after(word) - evidence.costOf(word))
    }

    private fun hitNearby(word: String): Boolean {
        val i = typed.indices.firstOrNull { typed[it] != word[it] } ?: return false
        return (sqDistance(typed[i], word[i]) ?: return false) <= 2.0f &&
            typed.regionMatches(i + 1, word, i + 1, typed.length - i - 1)
    }

    private fun doubled(word: String): Boolean {
        val i = word.indices.firstOrNull { typed[it] != word[it] } ?: word.length
        return i > 0 && typed[i] == typed[i - 1] && typed.regionMatches(i + 1, word, i, word.length - i)
    }

    // "olt" is usually "old". In "a olt" the surrounding words make "lot" much more likely.
    // For a single word, allow that reading to lead when the context strongly favors it.
    fun prefer(candidate: String, direct: String): Boolean {
        if (candidate == direct || !direct.all { it.isLetter() }) return false
        val here = after(candidate)
        return here - chance.alone(candidate) >= 2.0 && here - after(direct) >= 4.0
    }

    private companion object {
        // On this log scale, skip the extra search for clear matches and discard distant alternatives
        // even when the menu has space. The gap applies to both the near and the wider search.
        const val STRONG_MATCH = -2.0
        const val MIN_FIT = -12.0
        const val MAX_GAP = 4.0
    }
}
