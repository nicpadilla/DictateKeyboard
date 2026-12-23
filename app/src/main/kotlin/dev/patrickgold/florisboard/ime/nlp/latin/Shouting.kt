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
 * Whether [word], after [before], is in capitals only because everything there is: `BIRHTDAY` after "HAPPY". Its capitals
 * then say nothing about it, where in a text in small letters they mark an abbreviation, a code or a name (`NASDA`).
 *
 * The [WORDS_ASKED] words before it on its line have to be in capitals, too, and one of them has to be an ordinary word,
 * [isOrdinary] in small letters, so that a row of abbreviations is none (`HTML CSS`). Words of one letter are passed
 * over: "I" and "A" are written so anywhere.
 */
internal fun isShouted(word: String, before: CharSequence, isOrdinary: (String) -> Boolean): Boolean {
    if (!isInCapitals(word)) return false
    val near = wordsBack(before).map { it.text }.filter { it.length > 1 }.take(WORDS_ASKED).toList()
    return near.all(::isInCapitals) && near.any { it.length >= ORDINARY_FROM && isOrdinary(it.lowercase()) }
}

/** Whether [word] is two letters or more, all of them capitals, and nothing else but an apostrophe. */
private fun isInCapitals(word: String): Boolean =
    word.count { it.isUpperCase() } > 1 && word.all { it.isUpperCase() || it == '\'' || it == '’' }

private const val WORDS_ASKED = 2

/** `US`, `IT` and `OR` are abbreviations as well as words. */
private const val ORDINARY_FROM = 3
