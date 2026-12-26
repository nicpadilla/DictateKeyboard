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

import java.io.IOException
import kotlin.math.abs
import kotlin.math.ln

/**
 * Recognize other languages on the English keyboard. "Im" can stand for "I'm" or be German.
 * Common words provide evidence for a whole sentence. Less common words can confirm a pair like "im Sommer".
 * The ranks in [places] come from tools/glide-dict/pack_tables.py. English is language zero.
 */
internal class OtherLanguages(input: PackInput) {
    private val count = input.count().also { if (it !in 1..32) throw IOException("Invalid language count $it") }
    private val words = input.strings()
    private val places = input.rows(words.size)

    enum class Match { NONE, PREVIOUS_SENTENCE, CURRENT }

    fun isOneOfThem(word: String, before: CharSequence): Boolean = match(word, before) != Match.NONE

    /**
     * Whether [word] and the text [before] it are in another language: at least [WITNESSES] different words are, all of
     * them together say so by [ENOUGH], and so does the last one that says anything. After a name or a quote the text
     * is English again ("the coup d'etat was").
     *
     * [word] itself says less than the others. It may be the slip that this is asked about, and many a slip is a word
     * somewhere: `teh`, `si`, `ot`. But it alone may be a name in English and still speak for another language, so that
     * it gets no capital in the middle of one. As one of the words before a name says nothing: any language has it.
     */
    fun match(word: String, before: CharSequence): Match = match(word, before, confirmation = null)

    private fun match(word: String, before: CharSequence, confirmation: Int?): Match {
        val nats = DoubleArray(count)
        val witnesses = IntArray(count)
        val last = DoubleArray(count)
        val seen = HashSet<String>()
        fun hear(spelling: String, most: Double, isAsked: Boolean = false) {
            // In capitals it is an abbreviation: "the EU" holds no Portuguese "I", and "8 pm ET" no French "and".
            if (spelling.none { it.isLowerCase() }) return
            val key = keyOf(spelling)
            if (key.length < 2 || key in ChatSpellings) return
            val row = words.placeOf(key)
            if (row < 0) return
            val end = places.endOf(row)
            var position = places.startOf(row)
            val english = if (commonInEnglish(row)) places.numberAt(position++) else null
            val inEnglish = english?.let(::chanceAt)
            val isWitness = seen.add(key) && (english == null || english >= EVERYDAY)
            // Entries for a spelling come in language order. Read them once, without building a map per word.
            for (language in 1 until count) {
                if (position == end && inEnglish == null) break
                val rank = if (position < end && places.numberAt(position) / LANGUAGE == language) {
                    places.numberAt(position++) % LANGUAGE
                } else EXTRA
                val there = when {
                    rank == EXTRA -> null
                    rank < NAME -> chanceAt(rank)
                    isAsked -> chanceAt(rank - NAME)
                    else -> null
                }
                // A word of no list says nothing: it may be a rare one of any language, a name or a slip.
                val lead = when {
                    there != null -> there - (inEnglish ?: RARE)
                    inEnglish != null -> minOf(0.0, UNCOMMON - inEnglish)
                    else -> 0.0
                }
                if (lead > SAYS_SOMETHING && isWitness) witnesses[language]++
                if (last[language] == 0.0 && abs(lead) > SAYS_SOMETHING) last[language] = lead
                nats[language] += lead.coerceIn(-most, most)
            }
        }
        var end = before.length
        var firstWord = true
        var newSentence = false
        for (earlier in wordsBack(before).take(WORDS_ASKED)) {
            // A lone "I" can start an English sentence before the first word that counts.
            val start = earlier.start + earlier.text.length
            if (firstWord && (start until end).any { before[it] in ".!?:…“”\"" }) newSentence = true
            if (!earlier.text.equals("i", ignoreCase = true)) firstWord = false
            // In "she said je ne sais pas", English before "said" tells us little about "je ne".
            if (earlier.text.lowercase() in BEFORE_QUOTE && !commonInEnglish(words.placeOf(keyOf(word)))) break
            hear(earlier.text, MOST)
            end = earlier.start
        }
        hear(word, MOST_BY_ITSELF, isAsked = true)
        var result = Match.NONE
        for (language in 1 until count) {
            if (witnesses[language] < WITNESSES || nats[language] < ENOUGH || last[language] <= 0.0) continue
            if (confirmation != null && rankIn(confirmation, language) !in 0 until VERY_COMMON) continue
            if (!newSentence || rankIn(words.placeOf(keyOf(word)), language) >= 0) return Match.CURRENT
            result = Match.PREVIOUS_SENTENCE
        }
        return result
    }

    /** Two very common words like "yo no" can support a rare spelling such as "vendo". */
    fun followsCommonPair(before: CharSequence): Boolean {
        val last = wordsBack(before).take(2).toList()
        if (last.size != 2 || last[0].text.none { it.isLowerCase() } || last[1].text.none { it.isLowerCase() }) return false
        if (last[0].start + last[0].text.length + 1 != before.length ||
            last[1].start + last[1].text.length + 1 != last[0].start
        ) return false
        val a = words.placeOf(keyOf(last[0].text))
        val b = words.placeOf(keyOf(last[1].text))
        if (a == b || commonInEnglish(a) && commonInEnglish(b)) return false
        return anyLanguage(a) { language, rank -> rank < VERY_COMMON && rankIn(b, language) in 0 until VERY_COMMON }
    }

    /** Both words must belong to the same language and at least one must be common there. */
    fun sameLanguage(
        first: String, second: String, allowEnglish: Boolean = false, requireCommonSecond: Boolean = false,
    ): Boolean {
        if (first.length < 2 || second.length < 2 || second.none { it.isLowerCase() }) return false
        val left = words.placeOf(keyOf(first))
        val right = words.placeOf(keyOf(second))
        if (left < 0 || right < 0 || left == right) return false
        if (!allowEnglish && (commonInEnglish(left) || commonInEnglish(right))) return false
        return anyLanguage(left) { language, rank ->
            // Only the word we might restore can be an English name ("eu sou").
            val next = rankIn(right, language)
            next in 0 until NAME || !requireCommonSecond && next == EXTRA && rank != EXTRA
        }
    }

    /** "Enchanté de ..." can start another French sentence even if the first word lacks its accent. */
    fun continuesInSameLanguage(before: CharSequence, first: String, next: String): Boolean {
        val row = words.placeOf(keyOf(next))
        if (row < 0 || commonInEnglish(row) && places.numberAt(places.startOf(row)) < EVERYDAY) return false
        return match(first, before, confirmation = row) == Match.PREVIOUS_SENTENCE
    }

    private fun commonInEnglish(row: Int): Boolean = row >= 0 &&
        places.startOf(row) < places.endOf(row) && places.numberAt(places.startOf(row)) < LANGUAGE

    private inline fun anyLanguage(row: Int, accept: (Int, Int) -> Boolean): Boolean {
        if (row < 0) return false
        for (i in places.startOf(row) until places.endOf(row)) {
            val code = places.numberAt(i)
            if (code >= LANGUAGE && accept(code / LANGUAGE, code % LANGUAGE)) return true
        }
        return false
    }

    private fun rankIn(row: Int, language: Int): Int {
        if (row < 0) return -1
        for (i in places.startOf(row) until places.endOf(row)) {
            val code = places.numberAt(i)
            if (code / LANGUAGE == language) return code % LANGUAGE
            if (code / LANGUAGE > language) break
        }
        return -1
    }

    companion object {
        // An unsigned short holds the language number in its top five bits. The other eleven hold
        // the rank, with a flag for English names in other languages. EXTRA has no sentence rank.
        private const val LANGUAGE = 2048
        private const val NAME = 1024
        private const val EXTRA = 2047
        private const val VERY_COMMON = 100

        private val BEFORE_QUOTE = setOf(
            "said", "says", "say", "wrote", "writes", "yelled", "shouted", "whispered", "asked", "replied",
            "whispers", "shouts", "responds", "replies", "texted", "texts", "answer", "speak", "hear", "call",
            "spoke", "speaks", "hearing", "translated", "translate", "means", "goes", "like", "sang", "sing",
        )

        /** Enough to hear a language in, and few enough to hear at once that it changes. */
        private const val WORDS_ASKED = 8

        /** One word is a name, a quote or a slip. Two are how a sentence of another language begins. */
        private const val WITNESSES = 2

        /** Even two words that say nearly all they can. More of them pass that by themselves. */
        private const val ENOUGH = 3.0

        /** What a word says at most, however common: a single one in an English sentence is outvoted by two others. */
        private const val MOST = 4.0
        private const val MOST_BY_ITSELF = 2.0

        /** Below this a word is as good as shared, and no witness. */
        private const val SAYS_SOMETHING = 1.0

        /** Nor is one of so many everyday words of English, though others have it more often: `no`, `me`, `man`. */
        private const val EVERYDAY = 300

        /** ln P of a word that is not among the commonest of English, as far as one of another language's goes. */
        private const val RARE = -16.0

        /** ln P of an English word that other languages have as often, borrowed or as a name, and that says nothing. */
        private val UNCOMMON = ln(2e-5)

        /** ln P of a language's word at [place] of its list, the commonest at 0, by Zipf's law ([WordChance.alone]). */
        private fun chanceAt(place: Int): Double = ln(0.14) - 1.07 * ln(place + 1 + 2.7)

        /** As the table writes [word]: without the accents, which few people type on an English keyboard. */
        private fun keyOf(word: String): String = DictFold.foldAccents(word).replace('ı', 'i').replace('ø', 'o')
    }
}
