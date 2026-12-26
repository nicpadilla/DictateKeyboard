package dev.patrickgold.florisboard.ime.nlp.latin

/** Recover a short run of joined words. Two-word splits belong to [CorrectionDecision]. */
internal object MissedSpaces {
    private val functionWords = setOf(
        "a", "an", "the", "i", "you", "we", "he", "she", "it", "they", "my", "me", "your", "our",
        "this", "that", "is", "are", "was", "were", "have", "has", "had", "will", "can", "do", "did",
        "they're", "i'm", "we're", "you're", "i've", "i'll", "don't", "it's", "if", "as", "or", "so", "up",
        "out", "by", "about", "be", "get", "but", "who", "why", "when", "which", "would", "could", "should",
        "and", "to", "of", "in", "on", "for", "at", "with", "from", "not", "how", "what", "where",
    )

    private val unlikelyAfterA = setOf("a", "i", "in", "of", "on", "or", "and", "the", "to", "for", "it", "is")

    // An omitted apostrophe is common in the first word of a run. Never reinterpret "its", "were" or "ill".
    private val contractions = mapOf(
        "im" to "i'm", "ive" to "i've", "youre" to "you're", "theyre" to "they're", "dont" to "don't",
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
        fun walk(start: Int, lost: Int, near: Int, strong: Boolean, common: Boolean, droppedBefore: Boolean = false) {
            if (ambiguous || --remaining < 0 || words.size == 5) return
            starts[words.size] = start
            val prev = words.lastOrNull()
            for (end in minOf(start + 12, text.length) downTo start + 1) {
                val raw = text.substring(start, end)
                val part = if (start == 0) contractions[raw] ?: raw else raw
                if (prev == "a" && part in unlikelyAfterA) continue
                if (part.length == 1 && part != "a" && part != "i") continue
                if ((freq[part] ?: 0) < 155 || AutoCommitGate.isTaboo(part) || OffensiveWords.neverOffered(part)) continue
                // "Within the hour" should never turn into "with in the hour".
                if (words.indices.any {
                        val whole = text.substring(starts[it], end)
                        val minimum = when {
                            whole.length >= 7 -> 1
                            whole.length >= 6 -> 165
                            else -> 200
                        }
                        (freq[whole] ?: 0) >= minimum
                    }) continue
                val count = if (prev == null) Long.MAX_VALUE else pairs.countOf("$prev $part")
                if (count < 1L) continue
                val allCommon = common && count >= 8L
                val phrase = strong || words.size >= 2 &&
                    triples.countOf("${words[words.size - 2]} $prev $part") >= 2L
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
                            // Two ordinary letter taps can be the ends of an intact word, e.g. b + or + n.
                            val intact = droppedBefore && !close && part.length > 1 &&
                                text[start - 1] != text[end] && text.substring(start - 1, end + 1) in freq
                            if (!intact) {
                                walk(end + 1, lost + 1, if (close) near + 1 else near, phrase, allCommon, !close)
                            }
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
