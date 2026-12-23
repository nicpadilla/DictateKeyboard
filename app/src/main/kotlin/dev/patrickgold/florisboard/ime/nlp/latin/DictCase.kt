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
 * The share of a word list's spellings that must start with a capital before the list is trusted on case.
 *
 * Every list that was cased at all is far above it: Spanish, the lowest, writes 0.5 % of its words with a
 * capital, German almost half. The two below it were built without casing and caught a handful of capitals
 * from their corpus: Estonian 15 of 78,742 (Ameerikas, Microsoft), Vietnamese 5 of 13,314 (Nguyễn, Phan).
 */
internal const val KNOWS_CASE_SHARE = 0.001

/**
 * Whether a word list with these [spellings] writes words with a capital where they take one, so that a word
 * it stores small is small for a reason (#476). A dictation that opens in the middle of a sentence has its first
 * letter lowered only on that word; a list that does not know case leaves the speech service's capital alone.
 *
 * Any capital at all used to be enough, and the few that Estonian and Vietnamese caught made every name in them
 * count as a small word: Eesti, Jüri, Việt, Hà Nội came out small mid-sentence (#480). Vietnamese could not be
 * helped by its list anyway, because each syllable of a name is an ordinary word too.
 */
internal fun listKnowsCase(spellings: Collection<String>): Boolean {
    val capitals = spellings.count { it.firstOrNull()?.isUpperCase() == true }
    return capitals > 0 && capitals >= spellings.size * KNOWS_CASE_SHARE
}

/** Whether [spelling] has a capital anywhere: `Berlin`, `NASA`, and `iPhone`, which starts small. */
internal fun hasCapital(spelling: String): Boolean = spelling.any { it.isUpperCase() }

/**
 * Whether [typed] is to be written as the word list writes it, [spelling]: typed all in small letters where the list
 * has a capital (`nasa`, `ipad`, German `haus`), or with a big first letter where the list wants another form
 * (`Nasa`, `Ipad`, `Mccarthy`). That first capital says nothing, since the keyboard sets it itself at the start of
 * a sentence. Every other capital was typed on purpose, and stays.
 */
internal fun takesCapitalsOf(typed: String, spelling: String): Boolean = when {
    typed == spelling || !hasCapital(spelling) -> false
    !hasCapital(typed) -> true
    else -> !hasCapital(typed.drop(1)) && typed.equals(spelling, ignoreCase = true)
}

/**
 * [spelling] with a big first letter if [capitalized], as a word is written after a capital was typed. A word with a
 * capital of its own is right as it stands: `iPhone`, never `IPhone`. Of two words typed as one the first is asked:
 * `New York`, though the list writes `York` with one.
 */
internal fun withFirstCapital(spelling: String, capitalized: Boolean): String =
    if (capitalized && !hasCapital(spelling.substringBefore(' '))) {
        spelling.replaceFirstChar { it.uppercaseChar() }
    } else {
        spelling
    }
