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

import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which strings look like words, counted over the shipped English list. */
class LetterModelTest {

    private val english by lazy { LetterModel(EvalKeyboard.readDict("en.json").keys) }

    @Test
    fun `names and new words look like words, slips do not`() {
        val words = listOf("shado", "brexit", "yelling", "podcast", "marlena", "doomscroll").map(english::meanLog)
        val slips = listOf("tjhe", "wirk", "becuzxe", "hwllo", "thst", "poeple").map(english::meanLog)
        assertTrue(words.average() > slips.average() + 0.5, "$words against $slips")
    }

    @Test
    fun `it is a logarithm of a chance`() {
        for (word in listOf("the", "zzzzz", "q", "", "straße", "don't")) {
            val mean = english.meanLog(word)
            assertTrue(mean < 0.0 && mean > -25.0, "$word: $mean")
        }
        // With nothing counted, every letter is as likely as any other.
        assertEquals(-ln(27.0), LetterModel(emptyList()).meanLog("word"), 0.05)
    }

    @Test
    fun `other characters are neither for nor against`() {
        val apostrophe = LetterModel(listOf("don't")).meanLog("don't")
        assertEquals(LetterModel(emptyList()).meanLog("don't"), apostrophe, 1e-9, "the word is not counted")
    }
}
