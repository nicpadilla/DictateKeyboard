/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The two forms a dictionary's sorted words come in ([WordList]): the searches have to answer the same on both. */
class WordListTest {

    private val words = arrayOf(
        "a", "an", "and", "ant", "café", "can't", "cant", "elève", "o'clock", "the", "theme", "then", "they", "über", "ÿ",
    ).apply { sort() }

    private fun packed(words: Array<String>): PackedWordList {
        val starts = IntArray(words.size + 1)
        for (i in words.indices) starts[i + 1] = starts[i] + words[i].length
        return PackedWordList(words.joinToString("").toByteArray(Charsets.ISO_8859_1), starts)
    }

    private fun prefixAnswers(index: TouchBeamDecoder.PrefixIndex, prefix: String): List<Any?> {
        val range = index.rangeOf(prefix)
        val children = ArrayList<Triple<Char, Int, Int>>()
        if (range >= 0) {
            index.forEachChild((range ushr 32).toInt(), (range and 0xFFFFFFFFL).toInt(), prefix.length) { ch, lo, hi ->
                children.add(Triple(ch, lo, hi))
            }
        }
        return listOf(range, index.exactWord(range, prefix.length), children)
    }

    @Test
    fun `a packed list holds the very words of the strings`() {
        val packed = packed(words)
        assertEquals(words.size, packed.size)
        for ((i, word) in words.withIndex()) {
            assertEquals(word, packed.wordAt(i))
            assertEquals(word.length, packed.lengthOf(i))
            assertEquals(word, String(CharArray(word.length) { packed.charAt(i, it) }), "letter by letter")
        }
        assertFalse(packed.isEmpty())
        assertTrue(packed(emptyArray()).isEmpty())
    }

    @Test
    fun `startsWith is the string's own`() {
        for (list in listOf(StringWordList(words), packed(words))) {
            for ((i, word) in words.withIndex()) {
                for (prefix in listOf("", "a", "an", "caf", "café", "can'", "the", "theme", "themes", "ü", "x")) {
                    assertEquals(word.startsWith(prefix), list.startsWith(i, prefix), "$word, $prefix")
                }
            }
        }
    }

    @Test
    fun `a list without some of its strings is the others in their order`() {
        val list = List(6) { "$it" }
        assertEquals(listOf("1", "3", "4"), list.without(listOf(5, 0, 2, -1, 0)))
        assertEquals(emptyList(), list.without(list.indices.toList()))
        assertSame(list, list.without(listOf(-1)), "none of them is in it")
        val rng = Random(20_261_223)
        repeat(200) {
            val gone = List(rng.nextInt(8)) { rng.nextInt(-1, list.size) }
            assertEquals(list.filterIndexed { place, _ -> place !in gone }, list.without(gone), "$gone")
        }
    }

    @Test
    fun `the prefix index answers the same on both forms`() {
        val strings = TouchBeamDecoder.PrefixIndex(words)
        val packed = TouchBeamDecoder.PrefixIndex(packed(words), IntArray(0))
        for (prefix in listOf("", "a", "an", "ant", "ants", "c", "can", "can'", "caf", "th", "the", "they", "o'", "ü", "ÿ", "z")) {
            assertEquals(prefixAnswers(strings, prefix), prefixAnswers(packed, prefix), prefix)
        }
        assertEquals("the", packed.exactWord(packed.rangeOf("the"), 3))
        assertEquals(-1L, packed.rangeOf("thx"))
    }

    @Test
    fun `common prefixes keep their exact bounds including smaller searches inside them`() {
        val alphabet = ('a'..'z') + listOf('\'', 'à', 'ä', 'é', 'î', 'ö', 'ü', 'ÿ')
        val sorted = buildList {
            for (first in "ayü") {
                add("$first")
                for (second in "abé") {
                    add("$first$second")
                    for (last in alphabet) add("$first$second$last")
                }
            }
        }.sorted().toTypedArray()
        for (words in listOf(packed(sorted), StringWordList(sorted))) {
            val index = TouchBeamDecoder.PrefixIndex(words, IntArray(0))
            for (prefix in listOf("", "a", "aa", "ab", "y", "yé", "ü", "üé")) {
                val start = sorted.indexOfFirst { it.startsWith(prefix) }
                val end = sorted.indexOfLast { it.startsWith(prefix) } + 1
                for ((lo, hi) in listOf(start to end, start + 1 to end, start to end - 1)) {
                    val depth = prefix.length
                    val groups = (lo until hi).filter { sorted[it].length > depth }.groupBy { sorted[it][depth] }
                    val seen = mutableListOf<Char>()
                    index.forEachChild(lo, hi, depth) { ch, first, last ->
                        seen.add(ch)
                        assertEquals(groups[ch], (first until last).toList(), "$prefix$ch")
                    }
                    assertEquals(groups.keys.toList(), seen, prefix)
                    for (ch in alphabet + 'X') {
                        val expected = groups[ch]?.let { (it.first().toLong() shl 32) or (it.last() + 1).toLong() }
                        assertEquals(expected ?: -1L, index.narrow(lo, hi, depth, ch), "$prefix$ch")
                    }
                }
            }
        }
    }

    @Test
    fun `beam, completions and two-edit search find the same English words on both forms`() {
        val freq = EvalKeyboard.readDict("en.json").filterKeys { EvalKeyboard.typeable(it) }
        val sorted = freq.keys.toTypedArray().apply { sort() }
        val freqs = IntArray(sorted.size) { freq.getValue(sorted[it]) }
        val strings = TouchBeamDecoder.PrefixIndex(sorted, freqs)
        val packed = TouchBeamDecoder.PrefixIndex(packed(sorted), freqs)
        val alphabet = ('a'..'z').toSet()
        val none = { _: String -> 0.0 }
        fun answers(index: TouchBeamDecoder.PrefixIndex, typed: String, taps: FloatArray): List<Any?> = listOf(
            TouchBeamDecoder.decode(taps, typed, index, EvalKeyboard.layout, 24).map { it.word to it.cost },
            CorrectionReaders.completionsByTouch(taps, typed, typed, index, EvalKeyboard.layout, 8, none),
            CorrectionReaders.completionsByString(typed, index, alphabet, 8, KeyProximityInfo::normSqDistance, none),
            CorrectionReaders.cutShort(typed, index, 3),
            CorrectionReaders.distance2(typed, alphabet, index).sorted(),
        )
        val rng = Random(20_261_222)
        repeat(60) {
            val word = sorted[rng.nextInt(sorted.size)].take(8)
            val (typed, taps) = EvalKeyboard.cleanNeighbourSlip(word, rng, 1) ?: return@repeat
            assertEquals(answers(strings, typed, taps), answers(packed, typed, taps), typed)
        }
    }
}
