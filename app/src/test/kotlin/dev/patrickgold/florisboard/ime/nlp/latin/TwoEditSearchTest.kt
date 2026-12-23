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
import dev.patrickgold.florisboard.ime.nlp.mayTakeAtMark
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The search two edits away and the wider lead for rare words, on the shipped word list and tables (keyboards
 * project, phase 5). `DevSetReplayTest` measures what they are worth.
 */
class TwoEditSearchTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private fun provider(tuning: CorrectionReaders.Tuning = CorrectionReaders.Tuning()) =
        LatinLanguageProvider(ShippedHost(prefs)).also { it.tuning = tuning }

    private fun suggestions(provider: LatinLanguageProvider, prefix: String, word: String): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
    }

    private fun taken(provider: LatinLanguageProvider, prefix: String, word: String): String? =
        suggestions(provider, prefix, word).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    @Test
    fun `a word two edits away is taken when it clearly leads`() {
        val provider = provider()
        // Two pairs of letters the wrong way round, a misspelling the table does not hold: one edit reaches nothing.
        assertEquals("interesting", taken(provider, "That sounds really ", "intersetign"))
        assertEquals(AutoCommitGate.Path.TWO_EDITS, provider.lastDecision?.path)
    }

    @Test
    fun `kept to the strip, the word two edits away still leads it`() {
        val provider = provider(CorrectionReaders.Tuning(twoEditsAtSpace = false))
        val strip = suggestions(provider, "That sounds really ", "intersetign")
        assertNull(strip.firstOrNull { it.isEligibleForAutoCommit })
        assertEquals("interesting", strip.first { it.text.toString() != "intersetign" }.text.toString())
    }

    @Test
    fun `a word two edits away waits for the word's end`() {
        val provider = provider()
        val beautiful = suggestions(provider, "She is ", "beutifl").first { it.isEligibleForAutoCommit }
        assertEquals("beautiful", beautiful.text.toString())
        assertEquals(AutoCommitGate.Path.TWO_EDITS, provider.lastDecision?.path)
        // At an apostrophe or a hyphen the word goes on, and may be meant as typed (`lookn'`).
        assertTrue(beautiful.onlyAtWordEnd)
        assertFalse(mayTakeAtMark(beautiful, "beutifl", '\''))
        assertFalse(mayTakeAtMark(beautiful, "beutifl", '-'))
        assertTrue(mayTakeAtMark(beautiful, "beutifl", null))
    }

    @Test
    fun `a swear word two edits away is neither written nor offered`() {
        val provider = provider()
        val strip = suggestions(provider, "He is an ", "asohle")
        val decision = provider.lastDecision
        assertEquals("asshole", decision?.lead)
        assertEquals(AutoCommitGate.Path.TWO_EDITS, decision?.path)
        assertTrue(decision!!.confidence >= CorrectionReaders.Tuning().minConfidence, "it would lead clearly enough")
        assertNull(strip.firstOrNull { it.isEligibleForAutoCommit })
        assertTrue(strip.none { it.text.toString().equals("asshole", ignoreCase = true) })
    }

    @Test
    fun `a rare word Hunspell accepts needs a wider lead`() {
        val provider = provider()
        // Correct as typed, and once changed into a commoner word one or two edits away. `minsters` is a slip of `monsters`
        // often enough to be corrected where the lead is wide; the others are always left alone.
        assertNull(taken(provider, "We saw the ", "minsters"))
        assertNull(taken(provider, "We try to ", "civilize"))
        assertNull(taken(provider, "Students are not guaranteed a ", "practicum"))
        assertNull(taken(provider, "", "Practicum"), "at a sentence start, in lower case")
        // Without the wider lead the corrector would have taken them.
        val bare = provider(CorrectionReaders.Tuning(rareWordLead = 0.0))
        assertEquals("monsters", taken(bare, "We saw the ", "minsters"))
        assertNull(taken(bare, "We try to ", "civilize"))
    }
}
