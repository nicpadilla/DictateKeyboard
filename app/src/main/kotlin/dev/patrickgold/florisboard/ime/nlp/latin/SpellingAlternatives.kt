package dev.patrickgold.florisboard.ime.nlp.latin

/** Try a single change in how a sound is written. These alternatives always require a tap. */
internal object SpellingAlternatives {
    /** When Space leaves the text alone, the third choice can show the likely fix. */
    fun canReplaceThird(typed: String, current: String, fix: String, index: LowerIndex): Boolean {
        val rank = index.placeOf(current)
        if (rank in 0..999) return false
        if (current.startsWith(typed)) {
            // Keep common completions and inflections like "restrained" beside "restrain".
            if (rank in 0..9_999 || fix.startsWith(typed) && current.startsWith(fix)) return false
        } else if (current.length == typed.length + 1 && spellingDistance(typed, current) == 1) {
            return false
        }
        return true
    }

    private class Change(val from: String, val alternatives: List<String>)

    private val changes = run {
        val groups = listOf(
            "ee ea ie ei e ey i", "ai ay ei ey a ea", "ie i y ee ey", "i e a o u", "oa o ow oe ou",
            "au aw o or", "oo u ew ou eu", "ou ow", "er ar or ur ir our re", "air are ear ere", "ear ier eer",
            "igh y i", "ck k c q", "c s sc", "z s ss", "ce se", "ch sh tch", "ti ci si sh", "tion sion cion shun",
            "ture cher", "j g dg", "ge dge j", "t d", "v f ph", "x ks cks", "qu kw cw", "ng n", "th f",
            "wr r", "wh w", "kn n", "mb m", "gn n", "y ie ies", "y ey", "ough uff", "ough off", "gh f",
            "tion tian", "ant ent", "ance ence", "ery ary", "able ible", "al el le", "ian ion", "eigh ay",
            "ed t d", "ate it", "ry ery",
        )
        val forms = mutableMapOf<String, MutableSet<String>>()
        for (group in groups) {
            val spellings = group.split(' ')
            for (from in spellings) forms.getOrPut(from) { mutableSetOf() }.addAll(spellings - from)
        }
        forms.map { (from, others) -> Change(from, others.toList()) }.groupBy { it.from.first() }
    }

    fun suggest(typed: String, current: String?, index: LowerIndex, previous: String?, pairs: NgramCounts): String? {
        if (typed.length !in 4..15 || typed.any { it !in 'a'..'z' } || typed in index.freq) return null
        // Keep a correction that needs just one more key or a replacement letter.
        if (current != null && current.length in typed.length..typed.length + 1 &&
            spellingDistance(typed, current) == 1
        ) return null
        // A rare spelling shouldn't displace a much more common one, even in a familiar phrase.
        val bar = (current?.let { index.freq[it] } ?: 0) - 35
        var best: String? = null
        var high = bar - 1
        var alreadyOffered = false
        fun tryWord(word: String) {
            // Don't trade one match for another if the strip already offers "steak" for "steack".
            if (word == current) alreadyOffered = true
            if (alreadyOffered || word.length < 3 || word == typed) return
            val frequency = index.freq[word] ?: return
            if (frequency < bar || index.canonical[word] != word) return
            val score = frequency + if (previous != null && pairs.countOf("$previous $word") >= 10) 12 else 0
            if (score > high) {
                high = score
                best = word
            }
        }
        for (i in typed.indices) {
            val letter = typed[i]
            for (change in changes[letter].orEmpty()) {
                if (!typed.startsWith(change.from, i)) continue
                for (other in change.alternatives) {
                    tryWord(typed.replaceRange(i, i + change.from.length, other))
                }
            }
            if (i > 0 && typed[i - 1] == letter) tryWord(typed.removeRange(i, i + 1))
            else if (letter !in "aeiou") tryWord(typed.substring(0, i + 1) + typed.substring(i))
        }
        if (typed.endsWith('e')) tryWord(typed.dropLast(1)) else tryWord(typed + 'e')
        return best.takeUnless { alreadyOffered }
    }
}
