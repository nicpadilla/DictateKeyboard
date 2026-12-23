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

/** [unknownShare]: which of the last three words before a word nobody knows. */
class UnknownWordsTest {
    private val known = setOf("i", "just", "got", "the", "letter", "well", "don't", "dog", "you're")

    private fun share(before: String) = unknownShare(before) { it in known }

    @Test
    fun `the share of the last three words`() {
        assertEquals(0.0, share(""))
        assertEquals(0.0, share("I just got "))
        assertEquals(1.0, share("das ist ein "))
        assertEquals(2.0 / 3, share("I just got einen Brief "), 1e-9)
        assertEquals(0.5, share("The Brief "), "of the two there are")
        assertEquals(0.0, share("Der Brief: I just got "), "a fourth word back is not asked")
    }

    @Test
    fun `marks and full stops are passed, a line break is not`() {
        assertEquals(1.0 / 3, share("Got the Brief. \"I "), 1e-9)
        assertEquals(1.0 / 3, share("(got, the...) Brief!? "), 1e-9)
        assertEquals(0.0, share("das ist ein\nI "))
        assertEquals(0.0, share("das ist ein\n"))
        assertEquals(0.0, share("das ist ein\r\n"))
    }

    @Test
    fun `what is no word is neither known nor unknown`() {
        assertEquals(0.0, share("I got 12 @dana #monday bestbuy.com me@example.org https://x.org/a 3pm the "))
        assertEquals(0.5, share("Brief 12 @dana the "))
        assertEquals(0.0, share("🎉 -- & "))
    }

    @Test
    fun `possessives, contractions and compounds of known words are known`() {
        assertEquals(0.0, share("the dog's "))
        assertEquals(0.0, share("the dog’s letter "), "with a curly apostrophe")
        assertEquals(0.0, share("I don’t "))
        assertEquals(0.0, share("well-got "))
        assertEquals(0.5, share("the Hund's "))
        assertEquals(0.5, share("the well-gemeint "))
    }
}
