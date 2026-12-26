package dev.patrickgold.florisboard.ime.nlp.latin

import kotlin.math.abs

/** Shortlist common long words by shared runs of three letters. Only the best overlaps pay for edit distance. */
internal class LongSpellings(ranked: List<String>) {
    private val words = ranked.asSequence().take(40_000)
        .filter { it.length in 8..24 && it.all { c -> c in 'a'..'z' } }
        .toList()
    private val postings: Array<IntArray?>
    private val byLength = words.groupBy { it.length }
    private val qwerty = "qwertyuiop asdfghjkl zxcvbnm"

    // Adjacent errors spread across a word can break every run of three letters. Check equal-length
    // words separately, stopping at the first unrelated key. Use QWERTY only without a live layout.
    private fun nearby(typed: String, budget: Int, layout: KeyProximityInfo.Layout?): List<String> {
        val candidates = byLength[typed.length] ?: return emptyList()
        val neighbours = IntArray(typed.length) { i ->
            val key = typed[i]
            var mask = 0
            for (other in 'a'..'z') {
                if (key == other) continue
                val adjacent = if (layout != null) {
                    (layout.sqDistanceBetween(key, other) ?: Float.MAX_VALUE) <= 2.25f
                } else {
                    abs(qwerty.indexOf(key) - qwerty.indexOf(other)) == 1
                }
                if (adjacent) mask = mask or (1 shl (other - 'a'))
            }
            mask
        }
        val matches = ArrayList<String>(4)
        outer@ for (candidate in candidates) {
            var edits = 0
            for (i in typed.indices) {
                val c = candidate[i]
                if (typed[i] == c) continue
                if (++edits > budget || neighbours[i] and (1 shl (c - 'a')) == 0) continue@outer
            }
            if (edits > 0) matches.add(candidate)
            if (matches.size == 4) break
        }
        return matches
    }

    init {
        val buckets = arrayOfNulls<MutableList<Int>>(26 * 26 * 26)
        words.forEachIndexed { id, word ->
            triples(word) { key ->
                val group = buckets[key] ?: ArrayList<Int>().also { buckets[key] = it }
                if (group.lastOrNull() != id) group.add(id)
            }
        }
        postings = Array(buckets.size) { buckets[it]?.toIntArray() }
    }

    private inline fun triples(word: String, add: (Int) -> Unit) {
        for (i in 2 until word.length) {
            add(((word[i - 2] - 'a') * 26 + (word[i - 1] - 'a')) * 26 + (word[i] - 'a'))
        }
    }

    fun suggest(
        typed: String,
        context: List<String>,
        layout: KeyProximityInfo.Layout? = KeyProximityInfo.snapshot(),
    ): String? {
        if (typed.length !in 10..24 || typed.any { it !in 'a'..'z' }) return null
        val budget = minOf(5, typed.length / 3)
        val scores = ByteArray(words.size)
        val seen = mutableSetOf<Int>()
        triples(typed) { key ->
            if (seen.add(key)) postings[key]?.let { for (id in it) scores[id]++ }
        }
        // Frequency breaks ties. A strong phrase match can rescue a word with little overlap.
        val minimum = maxOf(3, seen.size / 3)
        val byOverlap = Array(seen.size + 1) { ArrayList<String>() }
        for (id in scores.indices) {
            val score = scores[id].toInt()
            if (score < minimum || byOverlap[score].size >= 32) continue
            val word = words[id]
            if (abs(word.length - typed.length) <= budget) byOverlap[score].add(word)
        }
        val best = byOverlap.reversed().asSequence().flatten().take(32).toList()
        val near = nearby(typed, budget, layout)
        return (context + near + best).distinct().asSequence()
            .filter { it.length in 8..24 && abs(it.length - typed.length) <= budget && !it.startsWith(typed) }
            .map { it to spellingDistance(typed, it) }
            .filter { (word, edits) -> edits in 1..minOf(budget, word.length / 3) }
            .minByOrNull { (word, edits) ->
                val bonus = when (word) {
                    in context -> 2
                    in near -> 1
                    else -> 0
                }
                edits * 3 - bonus
            }?.first
    }
}
