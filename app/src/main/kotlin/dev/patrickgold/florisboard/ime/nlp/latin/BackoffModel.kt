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

/**
 * A word-level back-off n-gram model of up to three words (keyboards project, apostrophe pairs): the conversational
 * n-grams [ApostrophePairs] weighs a word's two forms by. [lp10] is the log10 probability of a word after the words
 * before it as the ARPA format defines it: the longest n-gram the model holds, plus the back-off weights of the
 * histories it backed off from.
 *
 * Read from its pack ([PackedTables]), which holds some 380,000 n-grams in 2.6 MB: a word is a 16-bit number, an n-gram
 * is a row under its history, and a value is a whole number of thousandths. Divided by 1000 that is the double nearest
 * to the decimal the ARPA file has, as any parser of its text gives it, so the model computes what the offline check's
 * reader of the same file computes (`benchmark/lm/offline_check.py`'s `Arpa`), operation for operation.
 */
internal class BackoffModel(input: PackInput) {
    private val words = input.strings()
    private val wordLp = input.shorts(words.size)
    private val wordBo = input.shorts(words.size)

    /** The second word of each 2-gram, in a row under the first. Its place there numbers the two as a history. */
    private val second = input.rows(words.size)
    private val pairLp = input.shorts(second.size)
    private val pairBo = input.shorts(second.size)

    /** The third word of each 3-gram, in a row under the first two. */
    private val third = input.rows(second.size)
    private val tripleLp = input.shorts(third.size)

    /** How many words the model knows. */
    val size: Int get() = words.size

    val isEmpty: Boolean get() = size == 0

    /** How many n-grams of two and three words it holds. */
    val pairs: Int get() = second.size
    val triples: Int get() = third.size

    /** [word]'s place among the words the model knows, or -1 when it knows none such. */
    fun idOf(word: String): Int = words.placeOf(word)

    /**
     * log10 P([w] | [h1] [h2]), all three places of words the model knows: [h2] the word right before [w] and [h1] the
     * one before that, either -1 where there is none to condition on. As the ARPA format backs off: the 3-gram where
     * the model holds it, else the history's back-off weight plus the 2-gram's, else the word's back-off weight plus
     * the 1-gram's; a history the model does not hold weighs nothing.
     */
    fun lp10(w: Int, h1: Int, h2: Int): Double {
        if (h1 >= 0 && h2 >= 0) {
            val history = second.placeOf(h1, h2)
            if (history < 0) return lp10(w, -1, h2)
            val triple = third.placeOf(history, w)
            return if (triple >= 0) value(tripleLp[triple]) else value(pairBo[history]) + lp10(w, -1, h2)
        }
        if (h2 >= 0) {
            val pair = second.placeOf(h2, w)
            return if (pair >= 0) value(pairLp[pair]) else value(wordBo[h2]) + value(wordLp[w])
        }
        return value(wordLp[w])
    }

    private fun value(stored: Short): Double = if (stored == NEVER) NEVER_LP10 else stored / 1000.0

    private companion object {
        /** What ARPA writes for "never", the start of a sentence as a next word; more thousandths than 16 bits hold. */
        const val NEVER_LP10 = -99.0
        const val NEVER: Short = Short.MIN_VALUE
    }
}
