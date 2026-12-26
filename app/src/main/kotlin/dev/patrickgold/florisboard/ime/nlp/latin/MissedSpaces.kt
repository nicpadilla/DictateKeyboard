package dev.patrickgold.florisboard.ime.nlp.latin

/** Recover a short run of joined words. [CorrectionDecision] handles ordinary two-word splits. */
internal object MissedSpaces {
    private val functionWords = setOf(
        "a", "an", "the", "i", "you", "we", "he", "she", "it", "they", "my", "me", "your", "our",
        "this", "that", "is", "are", "was", "were", "have", "has", "had", "will", "can", "do", "did",
        "they're", "i'm", "we're", "you're", "i've", "i'll", "don't", "it's", "if", "as", "or", "so", "up",
        "out", "by", "about", "be", "get", "but", "who", "why", "when", "which", "would", "could", "should",
        "and", "to", "of", "in", "on", "for", "at", "with", "from", "not", "how", "what", "where",
    )

    private val unlikelyAfterA = setOf("a", "i", "in", "of", "on", "or", "and", "the", "to", "for", "it", "is")

    // Only expand forms without a common competing meaning. "its", "were" and "ill" need the
    // same evidence as if the user had typed the spaces, as do "shell" and "shed".
    private val plain = setOf("id", "hed", "shed", "shell", "hell", "wed", "its", "were", "well", "ill", "lets")
    private val subjects = setOf("i", "we", "they", "he", "she", "you", "it")
    private val prefixes = setOf("meta", "proto")
    private val formsOfCan = setOf("can", "cannot", "can't")
    private val beForms = setOf("i'm", "we're", "you're", "they're", "he's", "she's", "it's", "that's")
    private val articles = setOf("a", "an")
    private val titles = setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr")

    private fun withNextWord(
        words: List<String>, next: String, before: String, windows: NgramCounts?, pairs: NgramCounts,
    ): String? {
        val word = words.lastOrNull() ?: return null
        val pair = ApostrophePairs.PAIRS[word] ?: return word
        if (windows == null || word == "your") return word
        val left = before.takeLast(64) + words.dropLast(1).joinToString("") { "$it " }
        val context = ApostrophePairs.contextOf(left, word, " $next") ?: return word
        return if (ApostrophePairs.changesWithNext(word, context, windows, pairs)) pair else word
    }

    // Prefer keeping every letter. Otherwise prefer one repeated miss at every gap.
    private const val NO_DROP = 3
    private fun rank(
        words: List<String>, length: Int, lost: Int, near: Int, gapKey: Char?, phrase: Boolean, common: Boolean,
    ): Int {
        if (words.size < 3 || words.last() == "or" || words.last() in titles) return 0
        val functions = words.count { it in functionWords || '\'' in it }
        if (functions == 0) return 0
        // In a short word even three common pieces can occur by accident. Require the whole phrase.
        if (length < 8 && (lost != 0 || !phrase || functions < 2)) return 0
        // Two low taps are evidence on their own. Never drop just one central tap as a space.
        if (near == 0 && lost == 1) return 0
        if (near < 2 && !phrase) {
            if (!common) return 0
            if (lost == 0 && words.size >= 4 && length <= words.size * 2 + 1) return 0
            if (words[0] + words[1] in prefixes) return 0 // "met a programming"
        }
        return when {
            lost == 0 -> NO_DROP
            lost == words.lastIndex && gapKey != null -> 2
            else -> 1
        }
    }

    /** Require common neighbours and a unique reading. A tap on a popup cannot stand for a space. */
    fun read(
        text: String,
        freq: Map<String, Int>,
        pairs: NgramCounts,
        triples: NgramCounts,
        layout: KeyProximityInfo.Layout?,
        points: FloatArray?,
        before: String,
        apostrophes: NgramCounts?,
        overSpelling: Boolean,
    ): String? {
        if (text.length !in 4..30 || text.any { it !in 'a'..'z' } || text in freq) return null
        val words = ArrayList<String>(5)
        val starts = IntArray(5)
        var answer: String? = null
        var ambiguous = false
        var best = 0
        var remaining = 96
        fun walk(
            start: Int, lost: Int, near: Int, strong: Boolean, common: Boolean,
            droppedBefore: Boolean = false, gapKey: Char? = null,
        ) {
            if (lost > 0 && (best == NO_DROP || overSpelling)) return
            if (--remaining < 0 || words.size == 5 || (overSpelling && words.size == 3)) return
            starts[words.size] = start
            val previous = words.lastOrNull()
            for (end in minOf(start + 12, text.length) downTo start + 1) {
                val raw = text.substring(start, end)
                val part = if (raw in plain) raw else Contractions.of(raw) ?: raw
                if ((previous in articles && part in unlikelyAfterA) || (previous == "i" && part == "i")) continue
                if ((previous == "i" || previous == "the") && part in articles) continue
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
                val prev = withNextWord(words, part, before, apostrophes, pairs)
                // "how she" and "how's he" have the same letters. Never move the S across that boundary.
                if (part == "he" && prev?.endsWith("'s") == true) continue
                val count = if (prev == null) Long.MAX_VALUE else pairs.countOf("$prev $part")
                // A modal can take many verbs that never occur in the small table ("you can swim").
                val modal = words.size == 2 && words.first() in subjects && prev in formsOfCan &&
                    end == text.length && part.length >= 3 && (freq[part] ?: 0) >= 210 && part !in functionWords
                val pair = words.size == 1 && end == text.length && lost == 0 &&
                    (prev in beForms && ApostrophePairs.isPredicate(part) || prev == "how's" && part in subjects)
                if (count < 1L && !modal && !pair) continue
                val allCommon = common && (count >= 8L || modal)
                val phrase = strong || words.size >= 2 &&
                    triples.countOf("${words[words.size - 2]} $prev $part") >= (if (text.length < 8 || overSpelling) 20L else 2L)
                if (prev != null) words[words.lastIndex] = prev
                words.add(part)
                if (end == text.length) {
                    val rank = when {
                        // A plain two-word split belongs to CorrectionDecision. Here the two words
                        // need a contraction and all of the letters, as in "idont" and "thatsit".
                        words.size == 2 && lost == 0 && words.any { '\'' in it } && part !in titles &&
                            (pair || count >= (if (text.length == 4) 20L else if (overSpelling) 8L else 1L)) -> NO_DROP
                        overSpelling && !phrase -> 0
                        else -> rank(words, text.length, lost, near, gapKey, phrase, allCommon)
                    }
                    if (rank > 0 && rank >= best) {
                        val found = words.joinToString(" ")
                        if (rank > best) ambiguous = false else if (answer != found) ambiguous = true
                        best = rank
                        answer = found
                    }
                } else if (words.size < 5) {
                    walk(end, lost, near, phrase, allCommon)
                    if (best < NO_DROP && end + 1 < text.length && layout != null && text[end] in layout.besideSpaceBar) {
                        val y = points?.getOrNull(2 * end + 1)
                        // A run of misses on the bottom row can cross the centres of the keys.
                        if (y?.isNaN() != true) {
                            val close = y != null && (layout.heightAboveSpaceBar(text[end], y) ?: 1f) < 0.6f
                            // Two ordinary letter taps can be the ends of an intact word, e.g. b + or + n.
                            // A third miss can surround the article in "thisbisbantest".
                            val intact = droppedBefore && !close && (part.length > 1 || lost == 1) &&
                                text[start - 1] != text[end] && text.substring(start - 1, end + 1) in freq
                            if (!intact) {
                                val same = text[end].takeIf { lost == 0 || it == gapKey }
                                walk(end + 1, lost + 1, if (close) near + 1 else near, phrase, allCommon, !close, same)
                            }
                        }
                    }
                }
                words.removeAt(words.lastIndex)
                if (previous != null) words[words.lastIndex] = previous
            }
        }
        walk(0, 0, 0, strong = false, common = true)
        return answer.takeUnless { ambiguous || remaining < 0 }
    }
}
