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
 * Whether [word], after [before], is in capitals only because everything there is: `BIRHTDAY` after "HAPPY". Its
 * capitals then say nothing about it, where in a text in small letters they mark an abbreviation, a code or a name
 * (`NASDA`).
 *
 * The [WORDS_ASKED] words before it on its line have to be in capitals, too, and one of them has to be an ordinary
 * word, [isOrdinary] in small letters, so that a row of abbreviations is none (`HTML CSS`). Words of one letter are
 * passed over: "I" and "A" are written so anywhere.
 */
internal fun isShouted(word: String, before: CharSequence, isOrdinary: (String) -> Boolean): Boolean =
    isInCapitals(word) && isShouting(before, isOrdinary)

/** Whether the text [before] a word is in capitals as [isShouted] asks it to be, and is no code (`SELECT ID FROM`). */
internal fun isShouting(before: CharSequence, isOrdinary: (String) -> Boolean): Boolean {
    val near = wordsBack(before).map { it.text }.filter { it.length > 1 }.take(WORDS_ASKED).toList()
    return near.all(::isInCapitals) && near.any { it.length >= ORDINARY_FROM && isOrdinary(it.lowercase()) } &&
        !isCode(before)
}

/**
 * Whether [word], after [before], is in capitals because its writer stresses it, in a text in small letters or as
 * its first word: `ABSOLUYELY`, `DONT`. An abbreviation is shorter, and what the list holds, [isListed] in small
 * letters, is right as it is.
 *
 * Names of [STRESSED_FROM] letters and more are written so as well (`KADOKAWA`), and nearly all of them are far from
 * any word: of 314 unlisted ones in what people posted 9 were slips and are put right, and 10 others are changed.
 */
internal fun isStressed(word: String, before: CharSequence, isListed: (String) -> Boolean): Boolean {
    if (!isInCapitals(word) || isCode(before)) return false
    val small = word.lowercase()
    return !isListed(small) &&
        (small.length >= STRESSED_FROM || small.length >= CONTRACTED_FROM && Contractions.of(small) != null)
}

/**
 * Whether the text [before] a word looks like code in capitals: its line has a mark of code, or its paragraph a line
 * that begins like an SQL statement. The names in there are nobody's slips (`FNAME`, `ACCTS`).
 */
private fun isCode(before: CharSequence): Boolean {
    val paragraph = before.substring(before.lastIndexOf("\n\n") + 1)
    return paragraph.substringAfterLast('\n').any { it in CODE_MARKS } ||
        paragraph.lineSequence().any { it.trimStart().substringBefore(' ') in SQL_STATEMENTS }
}

/** Whether [word] is two letters or more, all of them capitals, and nothing else but an apostrophe. */
private fun isInCapitals(word: String): Boolean =
    word.count { it.isUpperCase() } > 1 && word.all { it.isUpperCase() || it == '\'' || it == '’' }

/**
 * How much further than elsewhere a correction must lead in such a text before Space takes it. A surname the list lacks
 * has a capital to show for itself in other texts and none here (`FARLESS`). Measured on surnames and on slips people
 * made: this lead spares nearly half of the surnames that would be changed, for one corrected slip in 26.
 */
internal const val SHOUTED_LEAD = 0.75

private const val WORDS_ASKED = 2

/** With five letters it is as often an abbreviation one letter from a word: `INRIA`, `SWTOR`. */
private const val STRESSED_FROM = 6

/** `IM` and `IVE` are abbreviations as well. */
private const val CONTRACTED_FROM = 4

private const val CODE_MARKS = "*=;_<>{}[]\\|`$"
private val SQL_STATEMENTS =
    setOf("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "DROP", "GRANT", "TRUNCATE")

/** `US`, `IT` and `OR` are abbreviations as well as words. */
private const val ORDINARY_FROM = 3
