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

import kotlin.math.abs
import kotlin.math.ln

/**
 * Whether a text typed on the English keyboard is in another language at the moment: many who write two have one
 * keyboard, and to its corrector `een` is a slip of "even", `isso` "is so" and the German `im` a contraction.
 *
 * The commonest words of a language make up half of what is written in it, so a few of them are enough to know it by,
 * and the table holds no others (tools/glide-dict/generate_other_languages.py). Each of the words before counts for
 * what it says: how much more probable it is in that language than in English, in nats. `de` says much, `in` nothing,
 * and `the` speaks against all of them.
 *
 * [places] says of each word how common it is in which languages: the place in the list of one, as the language's
 * number times [LANGUAGE] plus the place. English is number 0, and [count] says how many there are. [names] says the
 * same of words that are names in English: `dan` is Indonesian for "and", and `eu` Portuguese for "I".
 */
internal class OtherLanguages private constructor(
    private val places: Map<String, IntArray>,
    private val names: Map<String, IntArray>,
    private val count: Int,
) {

    /**
     * Whether [word] and the text [before] it are in another language: at least [WITNESSES] different words are, all of
     * them together say so by [ENOUGH], and so does the last one that says anything. After a name or a quote the text
     * is English again ("the coup d'etat was").
     *
     * [word] itself says less than the others. It may be the slip that this is asked about, and many a slip is a word
     * somewhere: `teh`, `si`, `ot`. But it alone may be a name in English and still speak for another language, so that
     * it gets no capital in the middle of one. As one of the words before a name says nothing: any language has it.
     */
    fun isOneOfThem(word: String, before: CharSequence): Boolean {
        if (count == 0) return false
        val nats = DoubleArray(count)
        val witnesses = IntArray(count)
        val last = DoubleArray(count)
        val seen = HashSet<String>()
        fun hear(spelling: String, most: Double, isAsked: Boolean = false) {
            // In capitals it is an abbreviation: "the EU" holds no Portuguese "I", and "8 pm ET" no French "and".
            if (spelling.none { it.isLowerCase() }) return
            val key = keyOf(spelling)
            if (key.length < 2 || key in ChatSpellings) return
            val isNew = seen.add(key)
            val found = names[key]?.takeIf { isAsked }?.let { it + (places[key] ?: IntArray(0)) } ?: places[key]
            val placeInEnglish = found?.firstOrNull { it < LANGUAGE }
            val inEnglish = placeInEnglish?.let(::chanceAt)
            val isWitness = isNew && (placeInEnglish == null || placeInEnglish >= EVERYDAY)
            for (language in 1 until count) {
                val there = found?.firstOrNull { it / LANGUAGE == language }?.let { chanceAt(it % LANGUAGE) }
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
        for (earlier in wordsBack(before).take(WORDS_ASKED)) hear(earlier.text, MOST)
        hear(word, MOST_BY_ITSELF, isAsked = true)
        return (1 until count).any { witnesses[it] >= WITNESSES && nats[it] >= ENOUGH && last[it] > 0.0 }
    }

    companion object {
        /** What a language's number is multiplied by. More words than any list has. */
        private const val LANGUAGE = 10_000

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

        val EMPTY = OtherLanguages(emptyMap(), emptyMap(), count = 0)

        /** ln P of a language's word at [place] of its list, the commonest at 0, by Zipf's law ([WordChance.alone]). */
        private fun chanceAt(place: Int): Double = ln(0.14) - 1.07 * ln(place + 1 + 2.7)

        /** As the table writes [word]: without the accents, which few people type on an English keyboard. */
        private fun keyOf(word: String): String = DictFold.foldAccents(word).replace('ı', 'i').replace('ø', 'o')

        /**
         * Reads the table: lines that start with `#`, then one for each language, English first: its code, a tab, and
         * its commonest words in order, with a capital what is a name in English. Those are not counted: the place of a
         * name is that of the word after it. [EMPTY] where [text] is anything else.
         */
        fun parse(text: String): OtherLanguages {
            val languages = text.lineSequence().filter { it.isNotEmpty() && it[0] != '#' }.toList()
            if (languages.firstOrNull()?.startsWith("en\t") != true || languages.any { '\t' !in it }) return EMPTY
            val places = HashMap<String, IntArray>()
            val names = HashMap<String, IntArray>()
            languages.forEachIndexed { number, line ->
                var here = number * LANGUAGE
                for (word in line.substringAfter('\t').splitToSequence(' ')) {
                    val isName = word.first().isUpperCase()
                    val into = if (isName) names else places
                    into.merge(word.lowercase(), intArrayOf(here), IntArray::plus)
                    if (!isName) here++
                }
            }
            return OtherLanguages(places, names, languages.size)
        }
    }
}
