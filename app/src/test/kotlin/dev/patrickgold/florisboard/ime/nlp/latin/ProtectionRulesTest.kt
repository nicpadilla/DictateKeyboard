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
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The protection rules (keyboards project, phase 4a): what Space must leave as it was typed, on the shipped
 * word list and tables, and the pronoun's capital on a correction. `DevSetReplayTest` measures what they are worth
 * on the development cases, on correct text and on noisy taps.
 */
class ProtectionRulesTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    /** What the strip offers after [prefix] for [word], typed without taps. */
    private fun suggestions(prefix: String, word: String): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
    }

    /** What Space would take after [prefix] for [word]. */
    private fun taken(prefix: String, word: String): String? =
        suggestions(prefix, word).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    // ── Rule 1: tokens written that way on purpose ─────────────────────────────────────────────────────

    @Test
    fun `a handle, a hashtag, capitals, mixed case, digits and inner marks are tokens`() {
        assertTrue(LatinLanguageProvider.isProtectedToken("dana", "Can you ping @"))
        assertTrue(LatinLanguageProvider.isProtectedToken("monday", "#"))
        assertTrue(LatinLanguageProvider.isProtectedToken("JSON", "The API returns "))
        assertTrue(LatinLanguageProvider.isProtectedToken("iOS", "It runs on "))
        assertTrue(LatinLanguageProvider.isProtectedToken("GitHub", "It is on "))
        assertTrue(LatinLanguageProvider.isProtectedToken("mp3", "Play the "))
        assertTrue(LatinLanguageProvider.isProtectedToken("package.json", "Edit "))
        assertFalse(LatinLanguageProvider.isProtectedToken("dana", "Can you ping "))
        assertFalse(LatinLanguageProvider.isProtectedToken("don't", "I "), "an apostrophe belongs to the word")
        assertFalse(LatinLanguageProvider.isProtectedToken("Monday", "See you on "), "a capital alone is no token")
        assertFalse(LatinLanguageProvider.isProtectedToken("किताब", "मेरी "), "a vowel sign belongs to the word")
    }

    @Test
    fun `nothing changes a handle at Space, and the strip still offers it`() {
        // The dictionary spells Dana with a capital, and phase 2's preview wrote `@Dana`.
        assertNull(taken("Can you ping @", "dana"))
        assertTrue(suggestions("Can you ping @", "dana").any { it.text.toString() == "Dana" })
        assertEquals("Dana", taken("Can you ping ", "dana"), "the same word as a name is still capitalised")
    }

    // ── Rules 2, 5 and 6: a capitalised word in mid-sentence ─────────────────────────────────────────────

    @Test
    fun `a title's full stop does not start a sentence`() {
        assertTrue(LatinLanguageProvider.startsSentence(""))
        assertTrue(LatinLanguageProvider.startsSentence("It rained. "))
        assertTrue(LatinLanguageProvider.startsSentence("Done!\n"))
        assertFalse(LatinLanguageProvider.startsSentence("Our new manager is Ms. "))
        assertFalse(LatinLanguageProvider.startsSentence("Please send it to Dr. "))
        assertFalse(LatinLanguageProvider.startsSentence("I asked "))
        assertTrue(LatinLanguageProvider.startsSentence("We met Mrs. Smith. "), "only the title's own stop")
        // A colon and a space may begin a sentence, for the rules that leave a name alone; for the others, not.
        assertTrue(LatinLanguageProvider.startsSentence("Note: ", afterColon = true))
        assertFalse(LatinLanguageProvider.startsSentence("Note: "))
        assertFalse(LatinLanguageProvider.startsSentence("At 10:", afterColon = true), "no space, no sentence")
        assertFalse(LatinLanguageProvider.startsSentence("Ask Ms. ", afterColon = true))
    }

    @Test
    fun `the misspelling table leaves a name in mid-sentence alone`() {
        assertEquals("because", taken("I left ", "becuase"))
        assertEquals("Because", taken("", "Becuase"), "at a sentence start a capital is the sentence's")
        assertEquals("Because", taken("Note: ", "Becuase"), "and a sentence may start after a colon")
        assertNull(taken("I asked ", "Becuase"))
        // A key the table took back from phase 2's name filter: a misspelling in lower case, a name capitalised.
        assertEquals("caramel", taken("I love salted ", "carmel"))
        assertNull(taken("We drove to ", "Carmel"))
    }

    @Test
    fun `no rule turns a name in mid-sentence into another word`() {
        // The corrector read `Whistlers` as `Whistles`, the apostrophe rule `Fergusons` as `Ferguson's`.
        assertNull(taken("He drank six shots at ", "Whistlers"))
        assertNull(taken("The ", "Fergusons"))
        assertNull(taken("Ms. ", "Rafuse"))
        // The pronoun is no name: its contraction still gets its apostrophe.
        assertEquals("I'm", taken("Ironic, although ", "Im"))
    }

    // ── The pronoun's capital on the corrector's lead ───────────────────────────────────────────────────

    @Test
    fun `a corrected I contraction keeps the pronoun's capital`() {
        // A near-key slip of `i'll`: the corrector leads with the dictionary's lower-case `i'll`.
        assertEquals("I'll", taken("Okay sure, ", "u'll"))
        assertTrue(suggestions("Okay sure, ", "u'll").none { it.text.toString() == "i'll" }, "nor in the strip")
    }

    // ── Rules 3 and 4: the apostrophe restoration ──────────────────────────────────────────────────────

    @Test
    fun `no contraction after an article or a possessive`() {
        assertNull(taken("As is his ", "wont"))
        assertNull(taken("As was her ", "wont"))
        assertTrue(suggestions("As is his ", "wont").any { it.text.toString() == "won't" }, "still offered")
        // Only of a word that is one as typed, and not an `'s`: "her" is also the one spoken to.
        assertEquals("you're", taken("Tell her ", "youre"))
        assertEquals("what's", taken("Ask her ", "whats"))
    }

    @Test
    fun `no possessive out of a word that is one as typed`() {
        assertNull(taken("Treats like ", "apples"))
        assertEquals("Mondays", taken("Note: ", "mondays"), "the plural keeps its capital")
        // A contraction is restored as before, even where its bare form is listed.
        assertEquals("that's", taken("I think ", "thats"))
        assertEquals("what's", taken("So ", "whats"))
        assertEquals("someone's", taken("I think ", "someones"))
    }

    // ── Rule 7: what waits for the word's real end ───────────────────────────────────────────────────────

    @Test
    fun `a fix that only finishes the typed letters waits for the word's end`() {
        // `nothin` is in the misspelling table, and `nothin'` is the word: at the apostrophe it must not be taken.
        val nothing = suggestions("It's ", "nothin").first { it.isEligibleForAutoCommit }
        assertEquals("nothing", nothing.text.toString())
        assertTrue(nothing.onlyAtWordEnd)
        val fix = suggestions("I left ", "becuase").first { it.isEligibleForAutoCommit }
        assertFalse(fix.onlyAtWordEnd, "a fix that changes letters may be taken at a mark")
    }
}
