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
 * The share, 0 to 1, of the last three words of [before], the text before a word, that [isKnown] does not know:
 * somebody who writes German or Polish on the English keyboard is recognised by it, one word before the keyboard would
 * change the next. [isKnown] is asked in lower case, with `'` for every apostrophe.
 *
 * Counted across commas and full stops, but not across a line break: the line before may be another message or another
 * entry of a list. Passed over, as neither known nor unknown: numbers, `@names`, `#tags`, web and mail addresses. The
 * possessive of a known word is known, and so is a compound of known words (`well-known`).
 */
internal fun unknownShare(before: CharSequence, isKnown: (String) -> Boolean): Double {
    fun known(word: String): Boolean =
        isKnown(word) || word.endsWith("'s") && isKnown(word.dropLast(2)) ||
            '-' in word && word.split('-').all { isKnown(it) }

    var words = 0
    var unknown = 0
    var end = before.length
    while (end > 0 && words < WORDS_ASKED) {
        val last = before[end - 1]
        if (last == '\n' || last == '\r') break
        if (last.isWhitespace()) {
            end--
            continue
        }
        var start = end
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        val word = wordIn(before.substring(start, end))
        end = start
        if (word == null) continue
        words++
        if (!known(word)) unknown++
    }
    return if (words == 0) 0.0 else unknown.toDouble() / words
}

private const val WORDS_ASKED = 3

/** The word [token] holds between its marks, in lower case, or null where it is none anybody could know or not know. */
private fun wordIn(token: String): String? {
    if (token.startsWith('@') || token.startsWith('#') || token.any { it.isDigit() }) return null
    val word = token.trim { !DictFold.isWordChar(it) }.lowercase().replace('’', '\'')
    if (word.isEmpty()) return null
    // Whatever else holds it together, a dot, a slash, an @, makes it an address or a path.
    val whole = word.withIndex().all { (i, c) ->
        DictFold.isWordChar(c) || (c == '\'' || c == '-') && DictFold.isWordChar(word[i - 1])
    }
    return word.takeIf { whole }
}
