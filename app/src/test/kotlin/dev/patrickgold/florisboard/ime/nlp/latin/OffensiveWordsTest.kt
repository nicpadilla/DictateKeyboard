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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the keyboard brings up by itself, and what it leaves to the user, on the shipped word list ([OffensiveWords]).
 */
class OffensiveWordsTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val host by lazy { ShippedHost(prefs) }

    private val provider by lazy { LatinLanguageProvider(host) }

    private val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))

    private fun candidates(prefix: String, word: String): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = if (word.isEmpty()) EditorRange.Unspecified else EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, isPrivateSession = false) }
    }

    /** The strip after [prefix] for [word], in lower case; for an empty [word], the next words. */
    private fun strip(prefix: String, word: String): List<String> =
        candidates(prefix, word).map { it.text.toString().lowercase() }

    @Test
    fun `the two questions, in any case`() {
        assertTrue(OffensiveWords.neverOffered("Fucking") && OffensiveWords.neverWritten("Fucking"))
        assertTrue(OffensiveWords.neverWritten("sex"))
        assertFalse(OffensiveWords.neverOffered("sex"), "ordinary enough to complete")
        for (word in listOf("class", "duck", "shot", "cook", "virgin", "butt", "gay", "", "hell", "damn")) {
            assertFalse(OffensiveWords.neverWritten(word), word)
        }
    }

    @Test
    fun `the kinds are told apart`() {
        for (word in listOf("shit", "whore", "cunt", "cock", "dick", "slut", "tits", "fuck", "bitch", "pissed")) {
            assertTrue(OffensiveWords.isSwearWord(word) && OffensiveWords.neverOffered(word), word)
        }
        for (word in listOf("porn", "dildo", "rapist", "nigger", "faggot", "piss", "sex", "homo", "duck")) {
            assertFalse(OffensiveWords.isSwearWord(word), word)
        }
        assertTrue(OffensiveWords.ALL.none { OffensiveWords.isSwearWord(it) && OffensiveWords.isSlur(it) })
    }

    @Test
    fun `a swear word is not completed, and an ordinary word still is`() {
        for ((prefix, word) in listOf("What the " to "fuc", "" to "shi", "You " to "bitc", "" to "Fuc")) {
            val offered = strip(prefix, word)
            assertTrue(offered.none { OffensiveWords.neverOffered(it) }, "$word: $offered")
        }
        assertTrue("shirt" in strip("My ", "shi"))
        assertTrue("sexual" in strip("A ", "sexu"))
    }

    @Test
    fun `typed in full it is a word like any other`() {
        assertEquals("shit", strip("Oh ", "shit").first())
        assertEquals("fuck", strip("What the ", "fuck").first())
    }

    @Test
    fun `a slip that leaves a doubt is not read as one, at Space or by the spell checker`() {
        // Without a keyboard to say which keys lie side by side, fewer of them are clear than in OffensiveTyposTest.
        for ((prefix, slip) in listOf("Holy " to "shut", "Holy " to "shiy", "You " to "bitxh", "A " to "dicl")) {
            val taken = candidates(prefix, slip).filter { it.isEligibleForAutoCommit }.map { it.text.toString() }
            assertTrue(taken.none { OffensiveWords.neverOffered(it) }, "$slip: $taken")
            val fixes = runBlocking { provider.spellingFixesFor(slip, Subtype.DEFAULT, emptyList(), 5) }.orEmpty()
            assertTrue(fixes.none { OffensiveWords.neverOffered(it) }, "$slip, underlined: $fixes")
        }
        // One slip away and ordinary enough to be offered, they are not written for it either.
        for ((prefix, slip) in listOf(
            "a " to "shiload", "the " to "whrehouse", "such a " to "dumbas", "" to "seex", "A " to "penid",
            "It was " to "rspe", "What a " to "creap", "All about " to "thesex",
        )) {
            val taken = candidates(prefix, slip).firstOrNull { it.isEligibleForAutoCommit }?.text?.split(' ').orEmpty()
            assertTrue(taken.none { OffensiveWords.neverWritten(it) }, "$slip: $taken")
        }
        // A slur that is nearly always a slip of an ordinary word does not stay.
        assertEquals("like", candidates("I ", "kike").firstOrNull { it.isEligibleForAutoCommit }?.text?.toString())
        // Irish, and once changed into the other word at Space.
        assertNull(candidates("Oh ", "feck").firstOrNull { it.isEligibleForAutoCommit })
    }

    @Test
    fun `no form of the worst of them is forgotten`() = runBlocking {
        // What is swiped, completed and offered comes out of these words. A form nobody thought of shows here.
        val worst = listOf("fuck", "shit", "bitch", "whore", "cunt", "nigg", "fagg", "slut", "asshol", "arsehol", "wank")
        val harmless = setOf("enshittification", "Ishita", "shishito", "niggle", "niggling", "swank", "swanky", "Bookslut")
        val found = provider.getListOfWords(Subtype.DEFAULT).filter { word ->
            worst.any { it in word.lowercase() } && harmless.none { it.equals(word, ignoreCase = true) }
        }
        assertEquals(emptyList(), found)
    }

    @Test
    fun `it is no next word`() {
        for (prefix in listOf("what the ", "holy ", "piece of ", "son of a ", "oh ", "give a ", "you ", "mother ")) {
            val offered = strip(prefix, "")
            assertTrue(offered.isNotEmpty(), prefix)
            assertTrue(offered.none { OffensiveWords.neverOffered(it) }, "$prefix: $offered")
        }
    }

    @Test
    fun `it is not swiped, unless it is the user's own word`() = runBlocking {
        val swiped = provider.getListOfWords(Subtype.DEFAULT)
        assertTrue(swiped.none { OffensiveWords.neverOffered(it) })
        assertTrue("duck" in swiped && "sex" in swiped)
        host.learned.promote("shit", entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        val withOwn = provider.getListOfWords(Subtype.DEFAULT)
        assertEquals(1, withOwn.count { it == "shit" })
        assertTrue(provider.getFrequencyForWord(Subtype.DEFAULT, "shit") > 0.0)
        assertEquals(swiped.size + 1, withOwn.size)
    }

    @Test
    fun `a personal swipe keeps its own frequency when the next language loads`() = runBlocking {
        val added = "zorbaxxon"
        host.learned.promote(added, entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        val ordinary = provider.glideVocabulary(Subtype.DEFAULT, privateMode = false)
        assertTrue(added in ordinary.words)
        val frequency = ordinary.frequency(added)
        assertTrue(frequency > 0.0)
        val incognito = provider.glideVocabulary(Subtype.DEFAULT, privateMode = true)
        assertTrue(added !in incognito.words)
        assertEquals(0.0, incognito.frequency(added))
        provider.glideVocabulary(german, privateMode = false)
        assertEquals(frequency, ordinary.frequency(added))
    }

    @Test
    fun `other languages keep every word of their list`() = runBlocking {
        // German for "thick".
        assertTrue("dick" in provider.getListOfWords(german))
    }
}
