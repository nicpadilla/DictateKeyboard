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

import kotlin.math.exp
import kotlin.math.ln

/**
 * How probable an English word is after the words before it, in nats: what [ListedSlips] weighs one listed word against
 * another by.
 *
 * [LatinLanguageProvider.contextScore] answers another question. It says how much more expected a word is here than
 * elsewhere, on a scale of its own, and is silent where the tables are; that serves a typed word nobody lists, whose
 * readings all start from nothing. Two listed words both have a probability of their own, and what they are weighed
 * against, where the finger landed and how often each kind of slip happens ([SlipOdds]), is one too, so the three can
 * simply be added.
 *
 * The triple, backed by the pair, backed by the word's place in the list ([placeOf], the most frequent word at 0, -1
 * for a word the list lacks). The place because the list's own frequencies have only 128 steps for all its words:
 * `from` and `form` lie 7 apart, and one is 25 times as common.
 */
internal class WordChance(
    private val placeOf: (String) -> Int,
    private val pairs: NgramIndex,
    private val triples: NgramIndex,
    /** How often the corpus follows a word, or two, with any word at all: the tables keep only their commonest rows. */
    private val totals: NgramIndex,
) {
    /** ln P of [word] with nothing known about the words around it. */
    fun alone(word: String): Double {
        val place = placeOf(word)
        return if (place < 0) UNLISTED else LN_SHARE - STEEPNESS * ln(place + 1 + OFFSET)
    }

    /**
     * Order tap suggestions only. A few sightings can put a rare word ahead of a common one.
     * Give common words more weight at a sentence start, where there is no preceding word.
     */
    fun rankCompletions(before: List<String>, matches: Collection<String>): List<String> {
        val inContext = after(before)
        val weight = if (before == SENTENCE_START) 1.2 else 0.42
        return matches.map { it to (inContext(it) + weight * alone(it)) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /**
     * ln P of a word as the first of a sentence, or of what people begin as they begin one. They do so with a few
     * words, and "hi", "sorry" or "thanks" is there some ten times as common as elsewhere. Mixed with the word's own
     * frequency, since the conversations that were counted lack most names.
     */
    private fun first(): (String) -> Double {
        val sentences = totals.countOf(START).toDouble()
        if (sentences <= 0.0) return ::alone
        return { word -> ln(STARTS * pairs.countOf("$START $word") / sentences + (1 - STARTS) * exp(alone(word))) }
    }

    /**
     * ln P of a word after [before], the words before it, folded, oldest first; only the last two count. Where a
     * sentence starts, [SENTENCE_START] stands for them.
     */
    fun after(before: List<String>): (String) -> Double {
        val previous = before.lastOrNull() ?: return ::alone
        if (before == SENTENCE_START) return first()
        val pairTotal = totals.countOf(previous).toDouble()
        val two = if (before.size >= 2) before.takeLast(2).joinToString(" ") else null
        val tripleTotal = two?.let { totals.countOf(it).toDouble() } ?: 0.0
        return { word ->
            val one = exp(alone(word))
            val pair = if (pairTotal <= 0.0) {
                one
            } else {
                maxOf(countOr(pairs, "$previous $word", pairTotal * one / 2) / pairTotal, one * FLOOR)
            }
            val triple = if (tripleTotal <= 0.0) {
                pair
            } else {
                val count = countOr(triples, "$two $word", tripleTotal * pair / 2)
                (count + PAIR_WEIGHT * pair) / (tripleTotal + PAIR_WEIGHT)
            }
            ln(triple)
        }
    }

    /**
     * How often [table] saw [key]; for a row it does not keep, half of what the shorter history lets [expect], and
     * never more than the rarest rows kept have.
     */
    private fun countOr(table: NgramIndex, key: String, expect: Double): Double {
        val count = table.countOf(key)
        return if (count > 0L) count.toDouble() else minOf(LEFT_OUT_ROW, expect)
    }

    companion object {
        /** What stands for the words before one that begins a sentence. */
        private const val START = "<s>"
        val SENTENCE_START: List<String> = listOf(START)

        // The share of all words the one at a place has: 0.14 / (place + 2.7) ^ 1.07, the most frequent at 1. It
        // follows how often the tables' corpus holds those words within half a nat all the way down.
        private val LN_SHARE = ln(0.14)
        private const val STEEPNESS = 1.07
        private const val OFFSET = 2.7

        /** A word the list lacks: about one in nine million. */
        private const val UNLISTED = -16.0

        /** The most a row the tables left out can have been counted. */
        private const val LEFT_OUT_ROW = 5.0

        /** A pair never makes a word rarer than a fiftieth of what it is by itself. */
        private const val FLOOR = 0.02

        /** How many sightings of the two words before the pair is worth. */
        private const val PAIR_WEIGHT = 20.0

        /**
         * The share of the counted conversations in how a sentence begins; the rest is how common the word is anywhere.
         * Of the first words of 11,000 text messages, 6,000 chats and 8,600 mails, anything from 0.5 to 0.8 foretells
         * each kind as well, and all of them about twice as well as the word's frequency alone.
         */
        private const val STARTS = 0.7
    }
}
