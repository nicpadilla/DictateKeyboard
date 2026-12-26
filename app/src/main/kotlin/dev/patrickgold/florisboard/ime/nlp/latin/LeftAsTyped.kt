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
 * foreign words, jargon and brands. Nothing changes one at Space, no missed space is read into it, and the spell
 * checker does not underline it. It is never offered either, so a table this large (some 135,000 spellings, chosen by
 * tools/glide-dict/generate_left_as_typed.py) cannot put a wrong word in anybody's message.
 *
 * Two classes of those. Most are left [always]. Some are slips in plain English more often than they are meant (`habe`
 * for `have`, `jus` for `just`, `neve` for `never`): those are left only [amongOddWords], in a German sentence or a
 * message full of slang ([isAmongOddWords]), and with a capital in mid-sentence, where `Neve` is somebody.
 *
 * And words the list has with other capitals (`IKEA`, `DuPont`, `NATO`) that are as right with a big first letter
 * alone, when that is how they are typed ([withBigLetter]).
 *
 * The last section lists first names for greetings and introductions ([firstName]). Some also occur [amongOddWords].
 *
 * Kept as the bytes of the file, a word a line and sorted, and searched in halves by the line ends: as strings in a set
 * it would take ten times the megabyte it does.
 *
 * [lines] is the file, and [classes] says where in it the words of each class start and end, in the order of the file.
 */
internal class LeftAsTyped private constructor(private val lines: ByteArray, private val classes: List<IntRange>) {

    /** Whether [folded], a word in lower case, is left as typed wherever it stands. */
    fun always(folded: String): Boolean = holds(folded, ALWAYS)

    /** Whether [folded] is left as typed only where the text before is no plain English, or as a name. */
    fun amongOddWords(folded: String): Boolean = holds(folded, AMONG_ODD_WORDS)

    /** A first name that resembles an English word, such as "Timo" and "time". */
    fun firstName(folded: String): Boolean = holds(folded, FIRST_NAME)

    /**
     * Whether [folded], a word the list has with other capitals, is as right with a big first letter alone.
     * [inSentence]: where the user typed that letter themselves; at the start of a sentence the keyboard did, and more
     * words (`Nato`) get the list's capitals.
     */
    fun withBigLetter(folded: String, inSentence: Boolean): Boolean =
        holds(folded, BIG_LETTER) || inSentence && holds(folded, BIG_LETTER_IN_SENTENCE)

    /** Whether [word] is one of the lines of [kind], each of which ends in [LINE_END]. */
    private fun holds(word: String, kind: Int): Boolean {
        if (word.isEmpty() || kind >= classes.size) return false
        var from = classes[kind].first
        var until = classes[kind].last + 1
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

        // The classes, in the order of the file.
        private const val ALWAYS = 0
        private const val AMONG_ODD_WORDS = 1
        private const val BIG_LETTER = 2
        private const val BIG_LETTER_IN_SENTENCE = 3
        private const val FIRST_NAME = 4
        private const val CLASSES = 5
        private const val FIRST_NAME_MARK = "# as first names\n"

        val EMPTY = LeftAsTyped(ByteArray(0), emptyList())

        /**
         * Reads the table: some lines that start with `#`, then the classes, each sorted, with another such line
         * between two of them. Empty where the bytes are anything else, a table cut short included.
         */
        fun parse(bytes: ByteArray): LeftAsTyped {
            if (bytes.lastOrNull() != LINE_END) return EMPTY
            var at = 0
            while (at < bytes.size && bytes[at] == COMMENT) at = lineAfter(bytes, at)
            val classes = ArrayList<IntRange>(CLASSES)
            while (true) {
                val start = at
                while (at < bytes.size && bytes[at] != COMMENT) at = lineAfter(bytes, at)
                classes.add(start until at)
                if (at == bytes.size) break
                val next = lineAfter(bytes, at)
                if (classes.size == FIRST_NAME && bytes.decodeToString(at, next) != FIRST_NAME_MARK) return EMPTY
                at = next
            }
            // Older copies of the table end after the four spelling classes.
            return if (classes.size in FIRST_NAME..CLASSES) LeftAsTyped(bytes, classes) else EMPTY
        }

        private fun lineAfter(bytes: ByteArray, at: Int): Int {
            var i = at
            while (bytes[i] != LINE_END) i++
            return i + 1
        }
    }
}
