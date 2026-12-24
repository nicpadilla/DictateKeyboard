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

// Two forms of one word fit the same places, so what speaks for one of them is mostly that the tables saw it there
// more often. That says what others write about, and not which form this user hit: "the FDA approves" became
// "approved", and "the detention centre" American.
//
// Told by rule and not by a list, and only where the rule holds for the words of the list: `need` and `needed`, `pet`
// and `poet` are no such pairs.

/**
 * Whether [a] and [b], two English words in lower case one slip apart, are one word with two endings: `approves` and
 * `approved`, `peeve` and `peeves`.
 */
internal fun areEndingsOfOneWord(a: String, b: String): Boolean =
    hasEndingMore(a, b) || hasEndingMore(b, a) || isOtherEnding(a, b) || isOtherEnding(b, a)

/**
 * Whether [a] and [b], two English words in lower case, are one word as the British and the Americans spell it:
 * `centre` and `center`. Neither is ever a slip of the other. `realise` and `realize` are told apart where the keys
 * are ([SlipOdds]).
 */
internal fun areSpellingsOfOneWord(a: String, b: String): Boolean = isBritishFor(a, b) || isBritishFor(b, a)

/**
 * How much more than of other words has to speak for the other ending before it is written, in nats. Then grammar
 * does ("the kids are very excites"). Of 23 right words changed in 1,160,000 this keeps 19, and of 28 slips put right
 * it leaves 15 standing.
 */
internal const val ENDING_LEAD = 2.0

/** The fewest letters of a word that takes an ending here: `it`, `new` and `her` have nothing to do with `its`. */
private const val ENDED_FROM = 4

/** Whether [longer] is [word] with an `s`, or with a `d` after its own `e`: `peeves`, `excited`. */
private fun hasEndingMore(word: String, longer: String): Boolean =
    word.length >= ENDED_FROM && longer.length == word.length + 1 && longer.startsWith(word) && when (longer.last()) {
        's' -> !word.endsWith('s')
        'd' -> word.endsWith('e')
        else -> false
    }

/** Whether [a] ends in `es` where [b] ends in `ed`. */
private fun isOtherEnding(a: String, b: String): Boolean =
    a.length >= ENDED_FROM && a.length == b.length && a.endsWith("es") && b.endsWith("ed") &&
        a.regionMatches(0, b, 0, a.length - 1)

/** Whether [british] is how [american] is spelled in Britain. */
private fun isBritishFor(british: String, american: String): Boolean {
    val same = british.commonPrefixWith(american).length
    val head = british.substring(0, same)
    val rest = british.substring(same)
    val restThere = american.substring(same)
    // `centre`, `litres`, but not `tire` and `tier`.
    if (british.length == american.length) {
        return same >= 3 && head.last() !in VOWELS &&
            (rest == "re" && restThere == "er" || rest == "res" && restThere == "ers")
    }
    // `instalment`, `fulfil`, `wilful`: the one kind that is shorter in Britain.
    if (british.length + 1 == american.length) {
        if (!head.endsWith('l') || restThere != "l$rest") return false
        return rest.startsWith("ment") || rest.startsWith("ful") || rest.isEmpty() && hasTwoSyllables(head)
    }
    // The others have a letter more, after the letters both share.
    if (british.length != american.length + 1 || rest.drop(1) != restThere) return false
    return when (rest.first()) {
        // `colour`, `neighbourhood`, but not `four`.
        'u' -> head.length >= 3 && head.endsWith('o') && restThere.startsWith('r')
        // `travelled`, but not `filled`.
        'l' -> head.endsWith('l') && restThere.isNotEmpty() && hasTwoSyllables(head)
        // `judgement`, `likeable`.
        'e' -> head.endsWith('g') && restThere.startsWith("ment") || head.length >= 3 && restThere.startsWith("abl")
        // `paediatric`, `diarrhoea`, but not `poet`.
        'a', 'o' -> restThere.startsWith('e') && british.length >= 7
        else -> false
    }
}

private const val VOWELS = "aeiouy"

/** Whether vowels stand in two places of [text]: in `travel`, not in `peel`. */
private fun hasTwoSyllables(text: String): Boolean =
    text.indices.count { text[it] in VOWELS && (it == 0 || text[it - 1] !in VOWELS) } >= 2
