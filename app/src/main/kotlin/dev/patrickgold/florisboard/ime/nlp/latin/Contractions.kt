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
 * The contractions of English by their letters alone: `don't` for `dont`, `I'm` for `im`.
 *
 * One contraction in four is typed that way, so it is a form like any other word: a key can be missed in it (`dknt`,
 * `cabt`) and a letter left out (`didn`), and what comes of it may be a word of its own (`font`, `hea`). [SlipOdds]
 * reads it as one.
 *
 * A closed list, because the word list's own forms with an apostrophe are possessives and scraps as well (`don'ts`,
 * `wan't`). Folded, as the list's keys are.
 */
internal object Contractions {
    private val byLetters: Map<String, String> = listOf(
        "i'm", "i've", "i'll", "i'd", "you're", "you've", "you'll", "you'd", "he's", "he'll", "he'd", "she's", "she'll",
        "she'd", "it's", "it'll", "it'd", "we're", "we've", "we'll", "we'd", "they're", "they've", "they'll", "they'd",
        "that's", "that'll", "that'd", "there's", "there'll", "here's", "what's", "who's", "where's", "how's", "when's",
        "let's", "don't", "doesn't", "didn't", "can't", "couldn't", "won't", "wouldn't", "shouldn't", "mustn't",
        "isn't", "aren't", "wasn't", "weren't", "ain't", "haven't", "hasn't", "hadn't",
        "could've", "would've", "should've",
    ).associateBy { it.replace("'", "") }

    /**
     * Whether [typed] reads as two contractions of which the likelier may turn a sentence into its opposite: a missed
     * key makes `dint` of `don't`, and many write `didn't` so. Typed for `didn't` in comments, two in five became
     * `don't`. So it is offered, and never put in unasked.
     */
    fun isUnclear(typed: String): Boolean = typed == "dint"

    private val stems: Set<String> = byLetters.values.mapTo(HashSet()) { it.substringBefore('\'') }

    /** Whether one of them has [letters] before its apostrophe: `don` of `don't`. */
    fun hasStem(letters: String): Boolean = letters in stems

    /** The contraction written with [letters] and an apostrophe, or null. */
    fun of(letters: String): String? = byLetters[letters]

    /**
     * Whether [typed] is a letter or two away from a contraction's letters, so that it is worth asking how likely it
     * was one. Most half-typed words are not, and they are asked about at every key.
     */
    fun isNear(typed: String): Boolean = byLetters.keys.any { letters ->
        when (typed.length - letters.length) {
            0 -> typed.indices.count { typed[it] != letters[it] } <= 2
            1 -> isWithOneMore(typed, letters)
            -1 -> isWithOneMore(letters, typed)
            else -> false
        }
    }

    /** Whether [longer] is [shorter] with one letter put in. */
    private fun isWithOneMore(longer: String, shorter: String): Boolean {
        var same = 0
        while (same < shorter.length && longer[same] == shorter[same]) same++
        return longer.regionMatches(same + 1, shorter, same, shorter.length - same)
    }
}
