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
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NamesOfTwoWordsTest {
    @Test
    fun `a name is found by both its words`() {
        assertEquals("York", NamesOfTwoWords.lastWord(listOf("to", "new"), "york"))
        assertEquals("City", NamesOfTwoWords.lastWord(listOf("new", "york"), "city"))
        assertEquals("TV", NamesOfTwoWords.lastWord(listOf("apple"), "tv"))
        assertEquals("Swift's", NamesOfTwoWords.lastWord(listOf("taylor"), "swift's"))
        assertEquals("Joe's", NamesOfTwoWords.lastWord(listOf("trader"), "joe's"))
        assertNull(NamesOfTwoWords.lastWord(listOf("the"), "city"))
        assertNull(NamesOfTwoWords.lastWord(emptyList(), "city"))
        assertEquals("South", NamesOfTwoWords.firstWord("south", "africa"))
        assertEquals("Google", NamesOfTwoWords.firstWord("google", "maps"))
        assertEquals("St", NamesOfTwoWords.firstWord("st", "patrick's"))
        assertNull(NamesOfTwoWords.firstWord("south", "side"))
        assertNull(NamesOfTwoWords.firstWord("new", "city"))
    }

    // ── On the shipped word list and tables ──────────────────────────────────────────────────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    private fun content(text: String): EditorContent {
        val range = EditorRange(text.length - text.takeLastWhile { it.isLetter() || it == '\'' }.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    /** [text] with what Space and the revision of the word before make of its last two words. */
    private fun written(text: String): String = runBlocking {
        val content = content(text)
        val taken = provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true)
            .firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
        val revision = provider.revisionBefore(Subtype.DEFAULT, content, nextWritten = taken)
        val before = text.dropLast(content.composingText.length)
        val revised = if (revision == null) {
            before
        } else {
            before.dropLast(revision.typed.length + revision.between.length) + revision.revised + revision.between
        }
        revised + (taken ?: content.composingText)
    }

    @Test
    fun `both words of a name get their capital`() {
        for ((typed, meant) in listOf(
            "flying to new york" to "flying to New York", "use google maps" to "use Google Maps",
            "from south africa" to "from South Africa", "in the united states" to "in the United States",
            "a taylor swift" to "a Taylor Swift", "New york" to "New York", "in new York" to "in New York",
            "on black friday" to "on Black Friday", "at st albans" to "at St Albans",
            "I like elon musk's" to "I like Elon Musk's",
            "back from las vegas" to "back from Las Vegas", "in los angeles" to "in Los Angeles",
        )) {
            assertEquals(meant, written(typed), typed)
        }
    }

    @Test
    fun `so they do with a slip in the last one`() {
        for ((typed, meant) in listOf(
            "flying to new yoek" to "flying to New York", "use google mapd" to "use Google Maps",
            "in the united statrs" to "in the United States",
        )) {
            assertEquals(meant, written(typed), typed)
        }
    }

    @Test
    fun `the same words stay small elsewhere`() {
        for (text in listOf(
            "all the maps", "a new city", "the south side", "a swift", "north, park", "in south-east Asia",
            "run `google maps",
        )) {
            assertEquals(text, written(text), text)
        }
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        assertEquals("use google maps", written("use google maps"))
    }

    @Test
    fun `nor do they take one where the words before say that they are no name`() {
        for (text in listOf(
            "wearing my new jersey", "I bought a new jersey", "she got a really new jersey", "found a dead sea", "in a green bay",
            "some aloe vera", "Aloe vera", "she works pro bono", "pico de gallo", "is that your nick", "take the mick",
            "drives an 18 wheeler", "an 18-wheeler", "I need to hoover",
        )) {
            assertEquals(text, written(text), text)
        }
        for ((typed, meant) in listOf(
            "back in new jersey" to "back in New Jersey", "just a new jersey" to "just a New Jersey",
            "in the dead sea" to "in the Dead Sea", "ask vera" to "ask Vera", "and nick" to "and Nick", "Joey wheeler" to "Joey Wheeler",
        )) {
            assertEquals(meant, written(typed), typed)
        }
    }

    @Test
    fun `an apostrophe the editor has curled is no hindrance`() {
        assertEquals("on Mother’s Day", written("on mother’s day"))
    }

    @Test
    fun `the strip offers the last word as the name has it`() {
        fun offered(text: String) = runBlocking { provider.suggest(Subtype.DEFAULT, content(text), 8, true, true) }
            .map { it.text.toString() }
        assertTrue("City" in offered("to New York "), "${offered("to New York ")}")
        assertTrue("City" in offered("to New York ci"), "${offered("to New York ci")}")
        assertTrue("city" in offered("to New York city"), "and the typed word as it is")
        assertTrue("city" in offered("in the ci"), "${offered("in the ci")}")
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        assertTrue("city" in offered("to New York "), "${offered("to New York ")}")
    }

    @Test
    fun `the word may go on, so an apostrophe does not take the capital`() {
        fun taken(text: String) = runBlocking { provider.suggest(Subtype.DEFAULT, content(text), 8, true, true) }
            .single { it.isEligibleForAutoCommit }
        assertEquals("Maps", taken("google maps").text.toString())
        assertTrue(taken("google maps").onlyAtWordEnd)
        // A word with a capital of its own keeps it there: "new York-style".
        assertFalse(taken("new york").onlyAtWordEnd)
    }
}
