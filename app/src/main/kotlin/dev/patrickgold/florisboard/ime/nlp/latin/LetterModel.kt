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

import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * How much a string looks like a word of the language: how well each of its letters follows the two before it, counted
 * over the dictionary's words, each word once. `yeezy` and `shado` read like words and are left alone more readily than
 * `tjhe` or `wirk`, which nobody means.
 *
 * Kept in under 20 kB: one byte for each three letters in a row, their cost in steps of [STEP]. A list that ships has
 * them counted beforehand (`letter_costs` in tools/glide-dict/pack_tables.py, which has to count as [counted] does);
 * one that was downloaded has a few hundred thousand letters to count, which a slow phone should not do at a key press.
 *
 * @param costs what the third letter costs after the first two, for every three of [SYMBOLS]
 */
internal class LetterModel(private val costs: ByteArray) {

    /** [words] are the dictionary's words, folded; those with anything but the letters `a` to `z` are left out. */
    constructor(words: Iterable<String>) : this(counted(words))

    /** The mean natural logarithm of how likely each letter of [folded], and its end, is after the two before it. */
    fun meanLog(folded: String): Double {
        var sum = 0.0
        var first = EDGE
        var second = EDGE
        for (i in 0..folded.length) {
            val letter = if (i == folded.length) EDGE else folded[i] - 'a'
            sum += if (first < 0 || second < 0 || letter !in 0 until SYMBOLS) {
                UNKNOWN
            } else {
                -STEP * (costs[(first * SYMBOLS + second) * SYMBOLS + letter].toInt() and 0xFF)
            }
            first = second
            second = if (letter in 0 until SYMBOLS) letter else -1
        }
        return sum / (folded.length + 1)
    }

    companion object {
        /** The letters and the edge of a word. */
        private const val SYMBOLS = 27
        private const val EDGE = 26

        /** The bytes of a model. */
        const val SIZE = SYMBOLS * SYMBOLS * SYMBOLS

        /** How many sightings the shorter history is worth. */
        private const val PRIOR = 5.0

        private const val STEP = 1.0 / 12

        /** Anything else, an apostrophe or an accented letter, says nothing: as likely as any letter. */
        private val UNKNOWN = -ln(SYMBOLS.toDouble())

        private fun counted(words: Iterable<String>): ByteArray {
            val triples = IntArray(SIZE)
            for (word in words) {
                if (word.isEmpty() || word.any { it !in 'a'..'z' }) continue
                var history = EDGE * SYMBOLS + EDGE
                for (i in 0..word.length) {
                    val letter = if (i < word.length) word[i] - 'a' else EDGE
                    triples[history * SYMBOLS + letter]++
                    history = history % SYMBOLS * SYMBOLS + letter
                }
            }
            // A pair stands behind the triples it begins, a single letter behind its pairs: rare histories fall back on
            // shorter ones instead of ruling a letter out.
            val pairs = IntArray(SYMBOLS * SYMBOLS)
            val singles = IntArray(SYMBOLS)
            for (first in 0 until SYMBOLS) {
                for (rest in pairs.indices) pairs[rest] += triples[first * pairs.size + rest]
            }
            for (pair in pairs.indices) singles[pair / SYMBOLS] += pairs[pair]
            val costs = ByteArray(SIZE)
            for (history in pairs.indices) {
                var seen = 0
                for (letter in 0 until SYMBOLS) seen += triples[history * SYMBOLS + letter]
                val before = history % SYMBOLS
                for (letter in 0 until SYMBOLS) {
                    val byPair = (pairs[before * SYMBOLS + letter] + PRIOR / SYMBOLS) / (singles[before] + PRIOR)
                    val byTriple = (triples[history * SYMBOLS + letter] + PRIOR * byPair) / (seen + PRIOR)
                    costs[history * SYMBOLS + letter] = (-ln(byTriple) / STEP).roundToInt().coerceIn(0, 255).toByte()
                }
            }
            return costs
        }
    }
}
