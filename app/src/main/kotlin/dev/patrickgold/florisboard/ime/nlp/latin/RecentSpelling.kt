package dev.patrickgold.florisboard.ime.nlp.latin

/** A tap-only suggestion from the current paragraph. Never copy an unknown string out of the editor. */
internal object RecentSpelling {
    private val BEFORE_ING = setOf("am", "is", "are", "was", "were", "been", "be")
    private const val WINDOW = 160

    /** Look for a completion first, then a word one edit away. Use only the text already in hand. */
    fun find(typed: String, before: String, known: (String) -> Boolean): String? {
        if (typed.length !in 2..20 || before.length < 5 || !before.endsWith(' ') ||
            typed.any { it !in 'a'..'z' }
        ) return null
        val limit = maxOf(0, before.length - WINDOW)
        var end = before.length
        var near: String? = null
        while (end > limit) {
            val last = before[end - 1]
            if (last == '\n' || last == '\r' || last == '`') break
            if (!last.isLetter()) {
                end--
                continue
            }
            var start = end - 1
            while (start > limit && before[start - 1].isLetter()) start--
            val length = end - start
            if (length in 4..24 && before[start].equals(typed[0], ignoreCase = true) &&
                (start == 0 || start > limit && before[start - 1] in " (\"[") && endsWord(before, end)
            ) {
                if (length >= typed.length && before.regionMatches(start, typed, 0, typed.length, ignoreCase = true)) {
                    if (length == typed.length) return null
                    val word = before.substring(start, end).lowercase()
                    if (known(word)) return word
                } else if (near == null && typed.length >= 3 && length in typed.length - 1..typed.length + 1) {
                    val word = before.substring(start, end).lowercase()
                    if (spellingDistance(typed, word) == 1 && known(word)) near = word
                }
            }
            end = start
        }
        return near
    }

    private fun endsWord(before: String, end: Int): Boolean {
        val mark = before.getOrNull(end) ?: return true
        return mark in " ,!?;:)\"]" || mark == '.' && before.getOrNull(end + 1) == ' '
    }

    /** Two letters barely narrow the search. Keep common choices like "this" and "their" after "th". */
    fun keep(
        typed: String,
        current: String,
        recent: String,
        freq: Map<String, Int>,
        previous: String?,
        pairs: NgramCounts,
    ): Boolean {
        val score = freq[current] ?: 0
        if (typed.length == 2 && score >= 240 || typed.length == 3 && score >= 250) return true
        if (current.startsWith(typed) && (typed.length <= 3 || current.length == typed.length + 1) &&
            score >= (freq[recent] ?: 0) + 40
        ) return true
        // Keep "mission" available after "missions". A longer completion would hide its stem.
        if (current.startsWith(typed) && recent.startsWith(current)) return true
        if (recent.startsWith(typed)) {
            if (!current.startsWith(typed)) return false
            if (typed.length >= 4) {
                // A repeated noun should not crowd out "driving" after "he is driv".
                if (previous in BEFORE_ING && current.endsWith("ing") && !recent.endsWith("ing") &&
                    pairs.countOf("$previous $recent") == 0L
                ) return true
                // Favor a long repeat over a shorter, distinct word (conservatory vs consumer).
                // Keep weighing the phrase when the two share most of a stem (driver vs driving).
                if (recent.length >= current.length && typed.length * 2 <= current.length &&
                    current.commonPrefixWith(recent).length * 2 <= current.length
                ) return false
            }
        } else {
            // A word in progress ("watche" in "watches") can look like a slip of its stem ("watch").
            if (current.startsWith(typed) && typed.startsWith(recent)) return true
            if (current.length == typed.length && spellingDistance(typed, current) == 1) return true
        }
        // Keep "movie theater" after "this" and "ten minutes" after "mine".
        if (previous == null) return false
        val count = pairs.countOf("$previous $current")
        return count >= 10 && count > 3 * pairs.countOf("$previous $recent")
    }
}
