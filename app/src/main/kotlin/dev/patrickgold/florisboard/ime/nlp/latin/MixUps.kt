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
 * All of them are common words, so [ListedSlips] weighs them only once the next word is typed, and the words around
 * must bring most of what the limit asks. In 2.4 million words of comments, everyday sentences, tweets and text
 * messages that changed 11 words, nine of them rightly; written for one another on purpose, one in nine to two in three
 * are found. `of` for `have` is the one mix-up that needs a certain word before it: only `could`, `must` and their like
 * are ever followed by it ([AUXILIARIES]), and two of nine changes elsewhere were wrong ("still of the belief", "a new
 * version").
 *
 * Not every pair, nor both ways: the words around tell too badly whether `too` was written for `to`, `quite` for
 * `quiet`, or `whose` for `who's`, and `they're` is hardly ever found.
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
     * Words the strip alone offers for one another: here it costs nothing that the words around tell too little, and
     * the one who mixes them up looks for the other one there. No word that begins many commoner ones (`no` for
     * `know`): they would lose their place to it at every start.
     */
    private val OFFERED: Map<String, List<String>> = listOf(
        listOf("their", "there", "they're"), listOf("to", "too"), listOf("were", "where"), listOf("whose", "who's"),
        listOf("lose", "loose"), listOf("quite", "quiet"), listOf("choose", "chose"), listOf("advice", "advise"),
        listOf("affect", "effect"), listOf("accept", "except"), listOf("breath", "breathe"), listOf("bare", "bear"),
        listOf("brake", "break"), listOf("peace", "piece"), listOf("hear", "here"), listOf("weak", "week"),
        listOf("principal", "principle"), listOf("stationary", "stationery"), listOf("complement", "compliment"),
    ).flatMap { group -> group.map { word -> word to group - word } }.toMap() + ("payed" to listOf("paid"))

    /**
     * What a mix-up costs, in the nats of [SlipOdds]: less than mix-ups are rare, since only seventeen words are ever
     * asked about. The words around must still favour the other one four hundred to one.
     */
    const val COST = -2.0

    /**
     * The words after which `have` is heard as `of`, `not` between them or not: "could of been", "I'd of", "must not
     * of".
     */
    private val AUXILIARIES = setOf("could", "should", "would", "must", "might", "may")

    /** The words [typed], folded, may have been written for after [before], the words before it. */
    fun meantBy(typed: String, before: List<String>): List<String> =
        if (typed == "of" && !endsInAuxiliary(before)) emptyList() else MEANT[typed].orEmpty()

    /** The words to offer beside [typed], folded, after [before]: the same and those of [OFFERED]. */
    fun offeredFor(typed: String, before: List<String>): List<String> =
        (OFFERED[typed].orEmpty() + meantBy(typed, before)).distinct()

    private fun endsInAuxiliary(before: List<String>): Boolean {
        val last = if (before.lastOrNull() in NEGATIONS) before.getOrNull(before.size - 2) else before.lastOrNull()
        return last != null && (last.removeSuffix("n't") in AUXILIARIES || last.endsWith("'d"))
    }

    private val NEGATIONS = setOf("not", "never")

    fun isMixUp(typed: String, meant: String): Boolean = meant in MEANT[typed].orEmpty()
}
