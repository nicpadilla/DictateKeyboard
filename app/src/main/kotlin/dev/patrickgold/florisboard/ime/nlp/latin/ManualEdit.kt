package dev.patrickgold.florisboard.ime.nlp.latin

/** An uninterrupted series of backspaces inside a word typed here, followed by a replacement. */
internal class ManualEdit {
    private var original = ""
    private var position = -1
    private var remaining = 0

    private var lastWord = ""
    private var lastStart = -1

    /** Only the immediately preceding word, typed in this field without an automatic edit. */
    fun spaced(word: String, start: Int) {
        reset()
        if (start < 0 || word.length !in 4..24 || word.any { !it.isLetter() }) return
        lastWord = word
        lastStart = start
    }

    fun removeSpace(before: String, cursor: Int): String? {
        val word = lastWord.takeIf {
            it.isNotEmpty() && cursor == lastStart + it.length + 1 && before.endsWith("$it ")
        }
        reset()
        return word
    }

    fun reset() {
        lastWord = ""
        lastStart = -1
        original = ""
        position = -1
        remaining = 0
    }

    fun deleting(word: String, start: Int) {
        if (start == position && word.length == remaining && original.startsWith(word) && remaining > 0) {
            remaining--
            return
        }
        reset()
        if (start < 0 || word.length !in 4..24 || word.any { !it.isLetter() }) return
        original = word
        position = start
        remaining = word.length - 1
    }

    fun finished(word: String, start: Int): String? {
        val typed = original
        val prefix = remaining
        val samePlace = position == start
        reset()
        if (!samePlace || typed.isEmpty() || word.length !in 4..24 || word.length <= prefix ||
            !word.startsWith(typed.take(prefix)) || word.startsWith(typed, true) || typed.startsWith(word, true)
        ) return null
        val limit = minOf(3, minOf(word.length, typed.length) / 3)
        return typed.takeIf { spellingDistance(typed.lowercase(), word.lowercase()) in 1..limit }
    }
}

/** Edit distance with adjacent transpositions. Callers bound the length of both inputs. */
internal fun spellingDistance(left: String, right: String): Int {
    var twoBack = IntArray(right.length + 1)
    var last = IntArray(right.length + 1) { it }
    var row = IntArray(right.length + 1)
    for (i in left.indices) {
        row[0] = i + 1
        for (j in right.indices) {
            row[j + 1] = minOf(last[j + 1] + 1, row[j] + 1, last[j] + if (left[i] == right[j]) 0 else 1)
            if (i > 0 && j > 0 && left[i] == right[j - 1] && left[i - 1] == right[j]) {
                row[j + 1] = minOf(row[j + 1], twoBack[j - 1] + 1)
            }
        }
        val swap = twoBack
        twoBack = last
        last = row
        row = swap
    }
    return last[right.length]
}
