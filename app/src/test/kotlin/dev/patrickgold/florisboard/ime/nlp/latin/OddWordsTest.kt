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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When the text before a word counts as something else than plain English. */
class OddWordsTest {

    /** `u` and `gonna` are chat, words with an x are of another language, and all others say nothing. */
    private fun isOdd(before: String): Boolean = isAmongOddWords(before) {
        when {
            it.text == "u" || it.text == "gonna" -> Oddity.CHAT
            'x' in it.text -> Oddity.UNLISTED
            else -> Oddity.NONE
        }
    }

    @Test
    fun `a word of another language right before is enough`() {
        assertTrue(isOdd("ixh "))
        assertTrue(isOdd("she always says ixh "))
        assertTrue(isOdd("she always says ixh, 3 "), "a number is no word")
    }

    @Test
    fun `further back it takes two`() {
        assertFalse(isOdd("ixh said "))
        assertTrue(isOdd("ixh haxe said "))
        assertTrue(isOdd("ixh told u and "))
    }

    @Test
    fun `one chat spelling is not enough, two are`() {
        assertFalse(isOdd("u "))
        assertFalse(isOdd("are u "))
        assertTrue(isOdd("u gonna "))
        assertTrue(isOdd("if u say u "))
    }

    @Test
    fun `words that say nothing and an empty text are plain`() {
        assertFalse(isOdd(""))
        assertFalse(isOdd("I think they "))
    }

    @Test
    fun `what is long past does not count, nor does the line before`() {
        assertTrue(isOdd("ixh haxe one two three four five more "))
        assertFalse(isOdd("ixh haxe in one two three four five more "))
        assertFalse(isOdd("ixh haxe\n"))
    }

    @Test
    fun `a word is asked about where it stands`() {
        val asked = mutableListOf<Int>()
        isAmongOddWords("Zoya and Zoya ") {
            asked += it.start
            Oddity.NONE
        }
        assertEquals(listOf(9, 5, 0), asked)
    }
}
