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

/** The same for a list of so many [words], of which so many start with a capital. */
internal fun listKnowsCase(capitals: Int, words: Int): Boolean = capitals > 0 && capitals >= words * KNOWS_CASE_SHARE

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
    return listKnowsCase(capitals, spellings.size)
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
 * Whether Space may give the word after [before] the capitals of [spelling]. Not where it is part of something that is
 * no prose: a path, a command, an address (`~/github`, `lnkd.in/jess`, `--json`, `<usb.h`, `print(json`). There a word
 * is a name in small letters more often than not, and a capital breaks it.
 *
 * A bracket or a quotation mark may open the word, as long as nothing stands right before that. After a hyphen a big
 * first letter is as right as elsewhere (`made-in-China`), but other capitals only after a prefix (`pro-EU`): the parts
 * of `coq-au-vin` and `usb-pd` are no words of their own.
 */
internal fun mayTakeCapitals(spelling: String, before: CharSequence): Boolean {
    val last = before.lastOrNull() ?: return true
    if (last.isWhitespace()) return true
    val start = before.indexOfLast { it.isWhitespace() } + 1
    val joined = before.subSequence(start, before.length).trimStart { it in OPENING }
    return when {
        joined.isEmpty() || last in ENDS_A_WORD || joined.endsWith("..") -> true
        last == '-' -> joined.all { it.isLetter() || it == '-' || it == '\'' || it == '’' } &&
            joined.first().isLetter() &&
            (!hasCapital(spelling.drop(1)) || joined.dropLast(1).toString().lowercase() in PREFIXES)
        // Letters of a script that puts no space between words, an emoji.
        else -> last.code >= FIRST_NOT_ASCII && last !in OPENING
    }
}

private const val OPENING = "\"'“”‘’«»„([{*"
private const val ENDS_A_WORD = ",!?—–…"
private const val FIRST_NOT_ASCII = 0x80
private val PREFIXES = setOf(
    "anti", "ex", "inter", "intra", "mid", "multi", "non", "out", "pan", "post", "pre", "pro", "quasi", "self", "semi",
    "sub", "super", "trans", "ultra", "un",
)

/**
 * Whether [spelling] is right as it stands where a sentence begins, for the capital it has of its own: `iPhone`, never
 * `IPhone`. Of two words typed as one the first is asked: `new York` still becomes `New York`.
 */
internal fun hasItsOwnCapital(spelling: String): Boolean = hasCapital(spelling.substringBefore(' '))

/**
 * [spelling] with a big first letter if [capitalized], as a word is written after a capital was typed, unless it has a
 * capital of its own ([hasItsOwnCapital]).
 */
internal fun withFirstCapital(spelling: String, capitalized: Boolean): String =
    if (capitalized && !hasItsOwnCapital(spelling)) {
        spelling.replaceFirstChar { it.uppercaseChar() }
    } else {
        spelling
    }
