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
 * English words written for one another because they sound or look alike, not because a finger slipped: "bigger then
 * the", "when their is no", "could of been", "a letter form my". Nothing about the taps speaks for them, and their
 * letters say too little: `form` is typed for one `from` in ninety, twenty times as often as two letters are swapped
 * elsewhere.
 *
 * All of them are common words, so [ListedSlips] weighs them only once the next word is typed, and the words around must
 * bring most of what the limit asks. In 2.4 million words of comments, everyday sentences, tweets and text messages that
 * changed 11 words, nine of them rightly; written for one another on purpose, one in nine to two in three are found.
 *
 * Not every pair, nor both ways: the words around tell too badly whether `too` was written for `to`, `quite` for `quiet`,
 * or `whose` for `who's`, and `they're` is hardly ever found.
 */
internal object MixUps {
    /** The words each may have been written for. */
    private val MEANT: Map<String, List<String>> = mapOf(
        "form" to listOf("from"), "from" to listOf("form"),
        "then" to listOf("than"), "than" to listOf("then"),
        "there" to listOf("their"), "their" to listOf("there"),
        "weather" to listOf("whether"), "whether" to listOf("weather"),
        "past" to listOf("passed"), "passed" to listOf("past"),
        "where" to listOf("were"), "of" to listOf("have"), "to" to listOf("too"), "quiet" to listOf("quite"),
        "loose" to listOf("lose"), "chose" to listOf("choose"), "advise" to listOf("advice"),
    )

    /**
     * What a mix-up costs, in the nats of [SlipOdds]: less than mix-ups are rare, since only seventeen words are ever
     * asked about. The words around must still favour the other one four hundred to one.
     */
    const val COST = -2.0

    fun meantBy(typed: String): List<String> = MEANT[typed].orEmpty()

    fun isMixUp(typed: String, meant: String): Boolean = meant in meantBy(typed)
}
