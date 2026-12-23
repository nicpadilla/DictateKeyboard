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
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Words the English list writes with a capital, wherever in the word it stands: `Berlin`, `NASA`, `McCarthy`,
 * `iPhone`. On a list of a few words, so that the rule is tested and not what the shipped list happens to hold.
 */
class CapitalsTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val shipped = ShippedHost(prefs).apply { subtypes = listOf(Subtype.DEFAULT) }

    /** The keyboard as shipped, but for the English word list. */
    private val host = object : LatinLanguageProvider.Host by shipped {
        override fun dictText(lang: String): String = if (lang == "en") LIST else shipped.dictText(lang)
    }

    private val provider = LatinLanguageProvider(host)

    private val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))

    private fun candidates(prefix: String, word: String, subtype: Subtype = Subtype.DEFAULT): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(subtype, content, provider.maxCandidates, true, true) }
    }

    /** What Space leaves in the text for [word] after [prefix]. */
    private fun atSpace(prefix: String, word: String, subtype: Subtype = Subtype.DEFAULT): String =
        candidates(prefix, word, subtype).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString() ?: word

    @Test
    fun `typed small, a word gets the capitals the list writes it with`() {
        for ((typed, written) in listOf(
            "berlin" to "Berlin", "nasa" to "NASA", "tv" to "TV", "mccarthy" to "McCarthy", "ipad" to "iPad", "ebay" to "eBay",
        )) {
            assertEquals(written, atSpace("I saw the ", typed))
            assertEquals(written, atSpace("", typed))
        }
        assertEquals("table", atSpace("I saw the ", "table"))
    }

    @Test
    fun `a big first letter may be the keyboard's own, and is no spelling of its own`() {
        for ((typed, written) in listOf("Nasa" to "NASA", "Tv" to "TV", "Mccarthy" to "McCarthy", "Ipad" to "iPad")) {
            assertEquals(written, atSpace("", typed))
            assertEquals(written, atSpace("I saw the ", typed))
        }
        assertEquals("Berlin", atSpace("", "Berlin"))
        assertEquals("Table", atSpace("", "Table"))
    }

    @Test
    fun `the typed spelling stays one tap away`() {
        assertEquals(listOf("Ipad", "iPad"), candidates("", "Ipad").take(2).map { it.text.toString() })
    }

    @Test
    fun `any other capital was typed on purpose`() {
        for (typed in listOf("NASA", "NaSa", "IPAD", "iPad", "BERLIN", "McCarthy", "MCCARTHY", "EBay")) {
            assertEquals(typed, atSpace("I saw the ", typed))
        }
        // A handle and a hashtag too.
        assertEquals("nasa", atSpace("Ask @", "nasa"))
        assertEquals("nasa", atSpace("Look at #", "nasa"))
    }

    @Test
    fun `completed or put right after a big first letter, a word that starts small still does`() {
        assertTrue(candidates("", "Ipho").any { it.text.toString() == "iPhone" })
        assertTrue(candidates("", "Tabl").any { it.text.toString() == "Table" })
        assertEquals("iPhone", atSpace("Where is my ", "iphnoe"))
        assertTrue(candidates("", "Iphnoe").any { it.text.toString() == "iPhone" })
    }

    @Test
    fun `a slip in such a name is put right in mid-sentence, where names are left alone`() {
        // The list's own capital says that the word meant is a name as well, also when it is not the first letter.
        assertEquals("iPhone", atSpace("Where is my ", "Iphnoe"))
        assertEquals("Berlin", atSpace("We met in ", "Berlni"))
    }

    @Test
    fun `one's own spelling in the personal dictionary goes before the list's`() {
        shipped.learned.promote("nasa", entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        assertEquals("nasa", atSpace("I saw the ", "nasa"))
        assertEquals("iPad", atSpace("I saw the ", "ipad"))
        // Stored with its capitals, it says nothing against them.
        shipped.learned.promote("McCarthy", entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        assertEquals("McCarthy", atSpace("I saw ", "mccarthy"))
    }

    @Test
    fun `a dictation in mid-sentence keeps them`() {
        val small = runBlocking { provider.writtenSmallMidSentence() }
        for (word in listOf("NASA", "Nasa", "IPad", "Ipad", "McCarthy", "McCarthy's", "Berlin")) assertFalse(small(word), word)
        assertTrue(small("Table"))
    }

    @Test
    fun `a German noun keeps its capital beside an English brand of the same letters`() {
        assertEquals("Haus", atSpace("Das ist mein ", "haus", german))
        // `iHaus` in the English list is no English word written small.
        shipped.subtypes = listOf(german, Subtype.DEFAULT)
        assertEquals("Haus", atSpace("Das ist mein ", "haus", german))
        assertEquals("table", atSpace("Das ist mein ", "table", german))
    }

    @Test
    fun `a word is spelt by the list, with a big first letter only where it has no capital`() {
        assertEquals("iPhone", withFirstCapital("iPhone", capitalized = true))
        assertEquals("Table", withFirstCapital("table", capitalized = true))
        assertEquals("table", withFirstCapital("table", capitalized = false))
        assertEquals("", withFirstCapital("", capitalized = true))
        assertEquals("New York", withFirstCapital("new York", capitalized = true), "two words typed as one")
        assertEquals("iPhone case", withFirstCapital("iPhone case", capitalized = true))
        assertTrue(takesCapitalsOf("Nasa", "NASA") && takesCapitalsOf("ipad", "iPad"))
        // Only its capitals: a spelling with other letters is another rule's business.
        assertFalse(takesCapitalsOf("Etat", "État"))
        assertFalse(takesCapitalsOf("nAsa", "NASA") || takesCapitalsOf("NASA", "NASA") || takesCapitalsOf("Us", "us"))
    }

    private companion object {
        const val LIST = """{"the": 255, "a": 250, "I": 250, "is": 245, "my": 240, "saw": 200, "where": 215, "we": 230,
            "met": 190, "in": 245, "look": 210, "at": 235, "ask": 200, "table": 190, "stable": 170, "Berlin": 180, "NASA": 170,
            "TV": 210, "McCarthy": 160, "iPad": 175, "iPhone": 185, "eBay": 170, "iHaus": 130}"""
    }
}
