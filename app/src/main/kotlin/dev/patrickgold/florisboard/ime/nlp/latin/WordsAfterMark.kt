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
 * The next words offered in English where no word stands right before the cursor, but a comma, a number, a colon or an
 * emoji: the tables that know what follows a word have nothing for these, and the strip went empty in mid-sentence.
 *
 * Short lists do better than the tables would, looked up over the mark. In chats and reviews the word after a comma is
 * one of the first three here 20 to 24 times in a hundred, as often as the tables are right after a word; the word that
 * follows the one before the comma elsewhere, 13 times. After a number it is 15 to 18.
 */
internal object WordsAfterMark {
    private val AFTER_COMMA = listOf("i", "but", "and", "so", "you", "the", "it", "we")

    /** After a colon, an opening quote, an emoji: something begins. */
    private val BEGINNING = listOf("i", "the", "it", "you", "we", "this", "they", "that")

    /** After a closing quote or bracket, a percentage, a price, a year: the sentence goes on. */
    private val GOING_ON = listOf("and", "to", "is", "but", "of", "i", "for", "a")

    private val AFTER_NUMBER = listOf("minutes", "days", "years", "hours", "weeks", "months", "and", "times")
    private val AFTER_ONE = listOf("day", "hour", "week", "minute", "month", "year", "of", "and")
    private val AFTER_TIME = listOf("pm", "am", "and", "to", "on", "tomorrow", "today", "in")

    /** The words before a number that make it a time of day: "at 5", "until 11". */
    private val BEFORE_TIME = setOf("at", "by", "until", "till", "til", "before", "after", "from", "since", "past")

    private val CLOCK = Regex("""\d{1,2}[:.]\d\d""")
    private val HOUR = Regex("""1[0-2]|[1-9]""")
    private val YEAR = Regex("""(?:19|20)\d\d""")
    private const val DASHES = "-–—"
    private val ITEM = Regex("""\s*[0-9a-zA-Z]{1,2}\)""")

    /**
     * The likeliest next words after [text], which ends in the mark and a space, in small letters, or none where there
     * is nothing to go on with: in front of the first word of a line, behind its bullet or its number, and at the end
     * of a sentence.
     */
    fun after(text: CharSequence): List<String> {
        val line = text.takeLastWhile { it != '\n' && it != '\r' }.trimEnd()
        val last = line.lastOrNull() ?: return emptyList()
        return when {
            line.none { it.isLetterOrDigit() } || last in ".!?…" || ITEM.matches(line) -> emptyList()
            last == ',' || last == ';' || last in DASHES -> AFTER_COMMA
            last.isDigit() -> afterNumber(line)
            last == '"' -> if (line.count { it == '"' } % 2 == 1) BEGINNING else GOING_ON
            last == '%' || last == '”' || last.category == CharCategory.END_PUNCTUATION ||
                last.category == CharCategory.CURRENCY_SYMBOL -> GOING_ON
            else -> BEGINNING
        }
    }

    private fun afterNumber(line: CharSequence): List<String> {
        val number = line.takeLastWhile { !it.isWhitespace() }
        val before = line.dropLast(number.length).trimEnd().takeLastWhile { it.isLetter() }.toString().lowercase()
        return when {
            !number.first().isDigit() || YEAR.matches(number) -> GOING_ON
            CLOCK.matches(number) || HOUR.matches(number) && before in BEFORE_TIME -> AFTER_TIME
            number.contentEquals("1") -> AFTER_ONE
            else -> AFTER_NUMBER
        }
    }
}
