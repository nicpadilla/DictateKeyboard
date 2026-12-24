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

/** What a word of the text says about the English it stands in. */
internal enum class Oddity {
    /** Nothing: a word any text may hold, or a slip nobody put right, which looks as strange as a foreign word. */
    NONE,

    /** A spelling of chat (`u`, `gonna`): people who write so drop letters elsewhere too. */
    CHAT,

    /** A spelling people mean that the English list lacks: another language, slang. */
    UNLISTED,
}

/**
 * Whether the text before a word is not plain English at the moment, so that a spelling which is mostly a slip in plain
 * English (`habe`, `jus`) is more likely meant: "ich habe", "u jus tryna".
 *
 * It takes two witnesses among the last [WORDS_ASKED] words. An unlisted spelling right before the word counts for two,
 * since words of another language come in a row. One chat spelling does not: "u habe" is still "u have". Nor does a
 * word nobody can place, which is most often a slip that was left standing, nor a name, which every kind of text has:
 * [oddityOf], asked with the word as it stands there, decides which is which.
 */
internal fun isAmongOddWords(before: CharSequence, oddityOf: (WordBefore) -> Oddity): Boolean {
    var witnesses = 0
    var isNearest = true
    for (word in wordsBack(before).take(WORDS_ASKED)) {
        witnesses += when (oddityOf(word)) {
            Oddity.NONE -> 0
            Oddity.CHAT -> 1
            Oddity.UNLISTED -> if (isNearest) 2 else 1
        }
        if (witnesses >= 2) return true
        isNearest = false
    }
    return false
}

/** A message on a phone is hardly longer. Fewer miss the second witness, more find no more of them. */
private const val WORDS_ASKED = 8
