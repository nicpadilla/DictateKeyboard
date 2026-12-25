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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When capitals are those of the whole text, and when they are the word's own. */
class ShoutingTest {

    private val ordinary = setOf("happy", "check", "the", "it", "us", "don't")

    private fun isShouted(before: String, word: String) = isShouted(word, before) { it in ordinary }

    @Test
    fun `a word in capitals after others is shouted`() {
        assertTrue(isShouted("HAPPY ", "BIRHTDAY"))
        assertTrue(isShouted("oh wow. CHECK THE ", "WEBSIDE"))
        assertTrue(isShouted("THE \"", "WEBSIDE"))
        assertTrue(isShouted("DON'T ", "WOR'Y"), "an apostrophe is no small letter")
    }

    @Test
    fun `after words in small letters it is an abbreviation or a name`() {
        assertFalse(isShouted("", "NASDA"))
        assertFalse(isShouted("the ", "NASDA"))
        assertFalse(isShouted("THE new ", "NASDA"))
        assertFalse(isShouted("check THE ", "NASDA"))
        assertFalse(isShouted("The ", "NASDA"))
        assertFalse(isShouted("HAPPY\n", "NASDA"), "on a line of its own")
    }

    @Test
    fun `a row of abbreviations is not shouted`() {
        assertFalse(isShouted("HTML CSS ", "JSX"))
        assertFalse(isShouted("IT US ", "UKK"), "abbreviations as well as words")
        assertTrue(isShouted("CHECK HTML ", "WEBSIDE"))
    }

    @Test
    fun `I and A say nothing, as everybody writes them so`() {
        assertFalse(isShouted("think I ", "NASDA"))
        assertFalse(isShouted("I ", "NASDA"))
        assertTrue(isShouted("CHECK I ", "NASDA"))
    }

    @Test
    fun `code in capitals is not shouted`() {
        assertFalse(isShouted("THE CHECK = ", "WEBSIDE"))
        assertFalse(isShouted("CHECK THE; ", "WEBSIDE"))
        assertFalse(isShouted("SELECT THE CHECK ", "WEBSIDE"))
        assertFalse(isShouted("  SELECT IT\nCHECK THE ", "WEBSIDE"), "a statement over several lines")
        assertTrue(isShouted("SELECT IT\n\nCHECK THE ", "WEBSIDE"), "a paragraph further down")
        assertTrue(isShouted("SELECTED CHECK THE ", "WEBSIDE"))
    }

    @Test
    fun `a long word in capitals no list holds is stressed, and so is a contraction without its apostrophe`() {
        fun isStressed(before: String, word: String) = isStressed(word, before) { it in setOf("absolutely", "cant") }
        assertTrue(isStressed("I ", "ABSOLUYELY"))
        assertTrue(isStressed("", "ABSOLUYELY"))
        assertTrue(isStressed("I ", "DONT"))
        assertFalse(isStressed("I ", "ABSOLUTELY"), "it is right")
        assertFalse(isStressed("I ", "CANT"), "so is this, as a word")
        assertFalse(isStressed("the ", "NASDA"), "short enough for an abbreviation")
        assertFalse(isStressed("the ", "IM"))
        assertFalse(isStressed("export FNAME=", "LNAMES"), "code")
        assertTrue(isStressed("HTML CSS ", "ABSOLUYELY"), "though a row of abbreviations is no text")
        for (word in listOf("Absoluyely", "ABSOLUYEly", "ABSOLUYELY2")) assertFalse(isStressed("I ", word), word)
    }

    @Test
    fun `a word that is not all in capitals is none`() {
        for (word in listOf("webside", "Webside", "WEBsIDE", "I", "4K", "WEB-SIDE", "WEB1")) {
            assertFalse(isShouted("CHECK THE ", word), word)
        }
    }
}
