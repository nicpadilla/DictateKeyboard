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
 * Spellings the English word list lacks that people mean: slang (`tryna`), a dropped g (`chillin`), names (`Davido`),
 * foreign words, jargon and brands. Nothing changes one at Space, no missed space is read into it, and the spell checker
 * does not underline it. It is never offered either, so a table this large (some 135,000 spellings, chosen by
 * tools/glide-dict/generate_left_as_typed.py) cannot put a wrong word in anybody's message.
 *
 * Two classes. Most are left [always]. Some are slips in plain English more often than they are meant (`habe` for
 * `have`, `jus` for `just`, `neve` for `never`): those are left only [amongOddWords], in a German sentence or a message
 * full of slang ([isAmongOddWords]), and with a capital in mid-sentence, where `Neve` is somebody.
 *
 * Kept as the bytes of the file, a word a line and sorted, and searched in halves by the line ends: as strings in a set
 * it would take ten times the megabyte it does.
 *
 * [lines] is the file; the words of the first class stand from [first] up to [mark], those of the second from [odd] on.
 */
internal class LeftAsTyped private constructor(
    private val lines: ByteArray,
    private val first: Int,
    private val mark: Int,
    private val odd: Int,
) {

    /** Whether [folded], a word in lower case, is left as typed wherever it stands. */
    fun always(folded: String): Boolean = holds(folded, first, mark)

    /** Whether [folded] is left as typed only where the text before is no plain English, or as a name. */
    fun amongOddWords(folded: String): Boolean = holds(folded, odd, lines.size)

    /** Whether [word] is one of the lines from [start] up to [end], each of which ends in [LINE_END]. */
    private fun holds(word: String, start: Int, end: Int): Boolean {
        if (word.isEmpty()) return false
        var from = start
        var until = end
        while (from < until) {
            // The line the middle falls into: back to its start.
            var line = (from + until) ushr 1
            while (line > from && lines[line - 1] != LINE_END) line--
            val order = compare(line, word)
            when {
                order == 0 -> return true
                order > 0 -> until = line
                else -> from = lineAfter(lines, line)
            }
        }
        return false
    }

    /** How the line that starts at [line] sorts against [word]: below 0 before it, 0 where they are the same. */
    private fun compare(line: Int, word: String): Int {
        for (i in word.indices) {
            // The end of a line sorts before every letter, as a word does before the longer ones it begins.
            val order = lines[line + i] - word[i].code
            if (order != 0) return order
        }
        return if (lines[line + word.length] == LINE_END) 0 else 1
    }

    companion object {
        private const val LINE_END = '\n'.code.toByte()
        private const val COMMENT = '#'.code.toByte()

        val EMPTY = LeftAsTyped(ByteArray(0), 0, 0, 0)

        /**
         * Reads the table: some lines that start with `#`, the words left always, another line with `#`, and the words left
         * among odd words, each class sorted. Empty where the bytes are anything else, a table cut short included.
         */
        fun parse(bytes: ByteArray): LeftAsTyped {
            if (bytes.lastOrNull() != LINE_END) return EMPTY
            var first = 0
            while (first < bytes.size && bytes[first] == COMMENT) first = lineAfter(bytes, first)
            var mark = first
            while (mark < bytes.size && bytes[mark] != COMMENT) mark = lineAfter(bytes, mark)
            return if (mark == bytes.size) EMPTY else LeftAsTyped(bytes, first, mark, lineAfter(bytes, mark))
        }

        private fun lineAfter(bytes: ByteArray, at: Int): Int {
            var i = at
            while (bytes[i] != LINE_END) i++
            return i + 1
        }
    }
}
