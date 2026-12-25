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

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which words of the text before the one being typed are read, and how. */
class WordsBeforeTest {

    private fun back(before: String) = wordsBack(before).map { it.text }.toList()

    @Test
    fun `the words come nearest first, without the marks around them`() {
        assertEquals(listOf("hunger", "Haha", "ich"), back("\"ich, (Haha) hunger! "))
        assertEquals(listOf("hunger", "ich"), back("ich hunger"), "with no space after the last one")
        assertEquals(emptyList(), back(""))
        assertEquals(emptyList(), back("  ... 🎉 - "))
    }

    @Test
    fun `an apostrophe and a hyphen belong to the word they stand in`() {
        assertEquals(listOf("well-known", "o’clock", "don't"), back("don't o’clock 'well-known' "))
    }

    @Test
    fun `each word knows where it starts`() {
        assertEquals(listOf(11, 5, 0), wordsBack("Oh, \"heute ist\" ").map { it.start }.toList())
    }

    @Test
    fun `the line before is another text`() {
        assertEquals(listOf("milk"), back("Ich habe Hunger\nmilk "))
        assertEquals(emptyList(), back("Ich habe Hunger\n"))
    }

    @Test
    fun `numbers, names of accounts, tags, addresses and paths are no words`() {
        assertEquals(
            listOf("at", "see"),
            back("see 300 4u B2B @zoya #tbt example.com jane@example.com https://example.com/a src/main and/or at "),
        )
    }
}
