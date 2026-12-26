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

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordsAfterMarkTest {
    private fun assertOffers(word: String, vararg texts: String) {
        for (text in texts) {
            val offered = WordsAfterMark.after(text).take(3)
            assertTrue(word in offered, "$text: $offered")
        }
    }

    private fun assertNothing(vararg texts: String) {
        for (text in texts) assertEquals(emptyList(), WordsAfterMark.after(text), text)
    }

    @Test
    fun `a mark on a previous line says nothing about an indented line`() {
        assertNothing("I like it,\n  ", "at 5\r\n\t ", "only 1\r ")
        assertOffers("but", "at 5\n  I like it, ")
    }

    @Test
    fun `after a comma the sentence turns`() =
        assertOffers("but", "I like it, ", "it's late; ", "I like it - ", "so – ")

    @Test
    fun `a number is counted, or tells the time`() {
        assertOffers("minutes", "in 5 ", "I need 20 ", "for 2 ")
        assertOffers("day", "only 1 ")
        assertOffers("pm", "at 5 ", "until 11 ", "See you at 7:30 ", "from 9.15 ")
        // No clock shows it, and a year is not counted.
        assertOffers("minutes", "after 45 ")
        assertOffers("and", "in 2024 ", "costs $20 ", "about 50% ", "for 30€ ")
    }

    @Test
    fun `behind a quotation or a bracket the sentence goes on, in front of it one begins`() {
        assertOffers("and", "He said \"no\" ", "my brother (Tom) ", "called “home” ")
        assertOffers("the", "He said \" ", "Three things: ", "love it ❤️ ")
    }

    @Test
    fun `nothing where nothing has begun`() = assertNothing(
        "", "  ", "- ", "• ", "3) ", "a) ", "❤️ ", "First, this\n- ", "Done. ", "Really? ", "well… ", "Go! ",
    )

    @Test
    fun `the strip goes on there in English`() {
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        val provider = LatinLanguageProvider(ShippedHost(prefs))
        fun strip(text: String, subtype: Subtype = Subtype.DEFAULT): List<String> {
            val cursor = EditorRange.cursor(text.length)
            val content = EditorContent(text, 0, cursor, EditorRange.Unspecified, EditorRange.Unspecified)
            return runBlocking { provider.suggest(subtype, content, provider.maxCandidates, true, true) }
                .map { it.text.toString() }
        }
        for (text in listOf("ok, ", "see you at 5 ", "the list: ", "love you ❤️ ", "he (my brother) ", "2 ")) {
            assertEquals(provider.maxCandidates, strip(text).size, text)
        }
        assertTrue("I" in strip("yes, "), "the pronoun with its capital")
        assertEquals(emptyList(), strip("That was it. "))
        assertEquals(emptyList(), strip(""))
        assertEquals(emptyList(), strip("ja, ", Subtype.DEFAULT.copy(primaryLocale = FlorisLocale.from("de"))))
    }
}
