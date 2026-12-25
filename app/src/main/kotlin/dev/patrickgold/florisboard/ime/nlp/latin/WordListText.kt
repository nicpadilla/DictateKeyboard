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

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * A word list as it is downloaded: a JSON object of words and their frequencies, `{"de":255,"je":255,…}`, in the order
 * of the list.
 *
 * One written as `tools/glide-dict/generate.py` writes it is read by hand, in a fraction of the time the JSON reader
 * takes while the app is not compiled yet, and the first word after a start waits for it. Anything else, an escaped
 * letter or a space say, is left to that reader, and so is what is no list at all: it throws there.
 */
internal object WordListText {
    private val serializer = MapSerializer(String.serializer(), Int.serializer())

    fun parse(text: String): Map<String, Int> = parsePlain(text) ?: Json.decodeFromString(serializer, text)

    /** The list in [text], or null where it is written in any other way. */
    private fun parsePlain(text: String): Map<String, Int>? {
        if (!text.startsWith('{') || '\\' in text) return null
        val words = LinkedHashMap<String, Int>(text.length / BYTES_A_WORD)
        var at = 1
        while (text.getOrNull(at) == '"') {
            val end = text.indexOf('"', at + 1)
            if (end < 0 || text.getOrNull(end + 1) != ':') return null
            val word = text.substring(at + 1, end)
            at = end + 2
            var frequency = 0
            val digits = at
            while (at < text.length && text[at] in '0'..'9') frequency = 10 * frequency + (text[at++] - '0')
            if (at == digits || at - digits > MOST_DIGITS) return null
            words[word] = frequency
            when (text.getOrNull(at)) {
                ',' -> at++
                '}' -> return words.takeIf { at == text.trimEnd().length - 1 }
                else -> return null
            }
        }
        return null
    }

    /** What a word takes in the file at the least, on average: room for all of them, so that the map never grows. */
    private const val BYTES_A_WORD = 11

    /** More of them may not fit an `Int`. */
    private const val MOST_DIGITS = 9
}
