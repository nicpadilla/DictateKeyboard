package dev.patrickgold.florisboard.ime.nlp.latin

import kotlin.math.abs

/** Shortlist common long words by shared runs of three letters. Only the best overlaps pay for edit distance. */
internal class LongSpellings(ranked: List<String>) {
    private val words = ranked.asSequence().take(40_000)
        .filter { it.length in 8..24 && it.all { c -> c in 'a'..'z' } }
        .toList()
    private val postings: Array<IntArray?>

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

    fun suggest(typed: String, context: List<String>): String? {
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
        return (context + best).distinct().asSequence()
            .filter { it.length in 8..24 && abs(it.length - typed.length) <= budget && !it.startsWith(typed) }
            .map { it to spellingDistance(typed, it) }
            .filter { (word, edits) -> edits in 1..minOf(budget, word.length / 3) }
            .minByOrNull { (word, edits) -> edits * 2 - if (word in context) 1 else 0 }?.first
    }
}
