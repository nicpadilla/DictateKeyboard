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
 * A word of the text before the one being typed: as it stands there, without the marks around it, and where it starts.
 */
internal class WordBefore(val text: String, val start: Int)

/**
 * The words of [before], the text before a word, from the last one back to the start of its line: the line before may
 * be another message or another entry of a list. Passed over: numbers, `@names`, `#tags`, web and mail addresses,
 * paths.
 */
internal fun wordsBack(before: CharSequence): Sequence<WordBefore> = sequence {
    var end = before.length
    while (end > 0) {
        val last = before[end - 1]
        if (last == '\n' || last == '\r') break
        if (last.isWhitespace()) {
            end--
            continue
        }
        var start = end
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        wordIn(before, start, end)?.let { yield(it) }
        end = start
    }
}

/** The word [text] holds between [start] and [end], marks around it aside, or null where it is no word. */
private fun wordIn(text: CharSequence, start: Int, end: Int): WordBefore? {
    // With a digit in it it is a number or a code.
    if (text[start] == '@' || text[start] == '#' || (start until end).any { text[it].isDigit() }) return null
    var from = start
    var until = end
    while (from < until && !DictFold.isWordChar(text[from])) from++
    while (until > from && !DictFold.isWordChar(text[until - 1])) until--
    if (from == until) return null
    // Whatever else holds it together, a dot, a slash, an @, makes it an address or a path.
    for (i in from until until) {
        val joins = text[i] == '\'' || text[i] == '’' || text[i] == '-'
        if (!DictFold.isWordChar(text[i]) && !(joins && DictFold.isWordChar(text[i - 1]))) return null
    }
    return WordBefore(text.substring(from, until), from)
}
