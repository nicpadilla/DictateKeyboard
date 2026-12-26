package dev.patrickgold.florisboard.ime.nlp.latin

/** Rank Android's spelling suggestions. None of these choices change what Space writes. */
internal class EnglishSpellingOrder(
    private val typed: String,
    before: List<String>,
    private val chance: WordChance,
    private val sqDistance: (Char, Char) -> Float?,
) {
    private val after = chance.after(before)

    // Common words in this position have an advantage. Keep a clear slip such as "gifst" → "gifts"
    // ahead of a more common word that happens to be close ("gift").
    fun score(word: String): Double = 0.6 * after(word) + when {
        typed.length == word.length && CorrectionReaders.isSwap(typed, word) -> 1.2
        typed.length == word.length && hitNearby(word) -> 0.6
        typed.length == word.length + 1 && doubled(word) -> 0.9
        else -> 0.0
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
}
