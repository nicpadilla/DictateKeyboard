package dev.patrickgold.florisboard.ime.nlp.latin

/** Recover a short run of joined words. Two-word splits belong to [CorrectionDecision]. */
internal object MissedSpaces {
    private val functionWords = setOf(
        "a", "an", "the", "i", "you", "we", "he", "she", "it", "they", "my", "me", "your", "our",
        "this", "that", "is", "are", "was", "were", "have", "has", "had", "will", "can", "do", "did",
        "and", "to", "of", "in", "on", "for", "at", "with", "from", "not", "how", "what", "where",
    )

    /** Require common neighbours and a unique reading. A tap on a popup cannot stand for a space. */
    fun read(
        text: String,
        freq: Map<String, Int>,
        pairs: NgramCounts,
        triples: NgramCounts,
        layout: KeyProximityInfo.Layout?,
        points: FloatArray?,
    ): String? {
        if (text.length !in 8..30 || text.any { it !in 'a'..'z' } || text in freq) return null
        val words = ArrayList<String>(5)
        val starts = IntArray(5)
        var answer: String? = null
        var ambiguous = false
        var remaining = 96
        fun walk(start: Int, lost: Int, near: Int, strong: Boolean, common: Boolean) {
            if (ambiguous || --remaining < 0 || words.size == 5) return
            starts[words.size] = start
            val prev = words.lastOrNull()
            for (end in minOf(start + 12, text.length) downTo start + 1) {
                val part = text.substring(start, end)
                if (part.length == 1 && part != "a" && part != "i") continue
                if ((freq[part] ?: 0) < 165 || AutoCommitGate.isTaboo(part) || OffensiveWords.neverOffered(part)) continue
                // "Within the hour" should never turn into "with in the hour".
                if (words.indices.any { (freq[text.substring(starts[it], end)] ?: 0) >= 200 }) continue
                val count = if (prev == null) Long.MAX_VALUE else pairs.countOf("$prev $part")
                if (count < 3L) continue
                val allCommon = common && count >= 25L
                val phrase = strong || words.size >= 2 &&
                    triples.countOf("${words[words.size - 2]} $prev $part") >= 3L
                words.add(part)
                if (end == text.length) {
                    // Two low taps are evidence on their own. Otherwise insist on a known triple
                    // or frequent pairs throughout. Never drop a single central tap as a space.
                    val convincing = near >= 2 || (phrase || allCommon) && (lost == 0 || near >= 1 || lost >= 2)
                    if (words.size >= 3 && convincing && words.any { it in functionWords }) {
                        val found = words.joinToString(" ")
                        if (answer != null && answer != found) ambiguous = true
                        answer = found
                    }
                } else if (words.size < 5) {
                    walk(end, lost, near, phrase, allCommon)
                    if (end + 1 < text.length && layout != null && text[end] in layout.besideSpaceBar) {
                        val y = points?.getOrNull(2 * end + 1)
                        // A run of misses on the bottom row can cross the centres of the keys.
                        if (y?.isNaN() != true) {
                            val close = y != null && (layout.heightAboveSpaceBar(text[end], y) ?: 1f) < 0.6f
                            walk(end + 1, lost + 1, if (close) near + 1 else near, phrase, allCommon)
                        }
                    }
                }
                words.removeAt(words.lastIndex)
            }
        }
        walk(0, 0, 0, strong = false, common = true)
        return answer.takeUnless { ambiguous || remaining < 0 }
    }
}
