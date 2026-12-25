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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * What the corrector tells the typing log of its reasons (keyboards project, phase 11), on the shipped word list and
 * tables. The words here only have to go through the rules; what the rules make of them is other tests' business.
 */
class TrialReasonsTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val provider by lazy {
        LatinLanguageProvider(ShippedHost(prefs)).also { runBlocking { it.readApostropheTables().join() } }
    }

    @BeforeTest
    fun start() {
        KeyProximityInfo.install(EvalKeyboard.layout)
        TouchTrace.forget()
        TrialReasons.clear()
        TrialReasons.isOn = true
    }

    @AfterTest
    fun end() {
        TouchTrace.forget()
        TrialReasons.clear()
        TrialReasons.isOn = false
        KeyProximityInfo.reset()
    }

    private fun content(before: String, word: String): EditorContent {
        val text = before + word
        val composing = EditorRange(before.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
    }

    private fun tap(typed: String) {
        TouchTrace.reset()
        for (ch in typed) {
            val centre = EvalKeyboard.centres[ch.lowercaseChar()]
            if (centre != null) TouchTrace.pendingTap(centre.first, centre.second) else TouchTrace.markPendingExact()
            TouchTrace.commit(ch.toString())
        }
    }

    /** What Space writes for [typed] after [before], or null where it stays. */
    private fun space(before: String, typed: String): String? {
        tap(typed)
        val strip = runBlocking {
            provider.suggest(Subtype.DEFAULT, content(before, typed), provider.maxCandidates, true, true)
        }
        return strip.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
    }

    private fun of(before: String, word: String) = TrialReasons.of(word, before)

    /** What is noted about [typed] after [before] once its strip was worked out. */
    private fun reasons(before: String, typed: String): TrialReasons.Reasons {
        space(before, typed)
        return assertNotNull(of(before, typed), typed)
    }

    @Test
    fun `a swear word offered for a close typo is separate from the automatic change`() {
        val why = reasons("Oh ", "shkt")
        assertEquals("shit", why.decided?.tapOnly)
        assertFalse(why.marked == "shit")
        assertNull(reasons("What the ", "fuvk").decided?.tapOnly)
    }

    @Test
    fun `a word the list lacks comes with the lead, its odds and the bar`() {
        val written = space("I will see you ", "tomprrow")
        assertEquals("tomorrow", written)
        val reasons = assertNotNull(of("I will see you ", "tomprrow"))
        val decided = assertNotNull(reasons.decided)
        assertEquals("tomorrow", decided.lead)
        assertTrue(decided.isTaken)
        assertTrue(decided.confidence >= decided.bar, "${decided.confidence} against ${decided.bar}")
        assertEquals("tomorrow", decided.readings.first().word)
        assertTrue(decided.readings.first().odds > decided.asTyped)
        assertTrue(decided.hasContext)
        assertNull(reasons.table)
        assertNull(reasons.slip)
        assertEquals("tomorrow", reasons.marked)
        assertEquals(TrialReasons.DECISION, reasons.ruleOf("tomorrow"))
        assertEquals(emptySet(), reasons.kept)
    }

    @Test
    fun `what Space writes always has a rule that says so`() {
        for ((before, typed) in listOf(
            "I will see you " to "tomprrow", "can you " to "goodmorning", "I am so interested " to "im",
            "I " to "dknt", "and " to "youre", "please " to "Beleive", "we " to "arent",
        )) {
            val written = assertNotNull(space(before, typed), typed)
            val reasons = assertNotNull(of(before, typed), typed)
            assertEquals(written, reasons.marked, typed)
            val isTold = reasons.ruleOf(written) != null || reasons.table.equals(written, ignoreCase = true) ||
                reasons.slip?.let { it.isTaken && it.word.equals(written, ignoreCase = true) } == true
            assertTrue(isTold, "$typed to $written")
        }
    }

    @Test
    fun `a word that is left says what kept it`() {
        assertEquals(setOf(TrialReasons.TOKEN), reasons("see you ", "thx4u").kept)
        assertEquals(setOf(TrialReasons.IN_CODE), reasons("run `", "cta").kept)
        assertEquals(setOf(TrialReasons.NAME_IN_SENTENCE), reasons("I met ", "Kaern").kept)
        assertEquals(emptySet(), reasons("I met ", "kaern").kept)
    }

    @Test
    fun `a word of the table of misspellings comes with its fix`() {
        assertEquals("check", space("Can you ", "chekc"))
        assertEquals("check", of("Can you ", "chekc")?.table)
    }

    @Test
    fun `a listed word comes with what it is a slip of, and with what would not do`() {
        assertEquals("you", space("thank ", "tou"))
        val taken = assertNotNull(of("thank ", "tou")?.slip)
        assertEquals("you", taken.word)
        assertTrue(taken.isTaken && taken.nats >= taken.limit, "${taken.nats} against ${taken.limit}")
        assertNull(of("thank ", "tou")?.decided, "it is on the list")

        assertNull(space("They were ", "bot"))
        val left = assertNotNull(of("They were ", "bot")?.slip)
        assertEquals("not", left.word)
        assertFalse(left.isTaken)
        assertTrue(left.nats < left.limit, "${left.nats} against ${left.limit}")
    }

    @Test
    fun `the reasons stay while the same word is worked out again, and go at another place`() {
        space("Can you ", "chekc")
        TrialReasons.begin("chekc", "Can you ")
        assertEquals("check", of("Can you ", "chekc")?.table)
        TrialReasons.begin("chekc", "Can you check and ")
        assertNull(of("Can you check and ", "chekc")?.table)
        // And what is known of it elsewhere is not told here.
        assertNull(of("Can you ", "chekc"))
    }

    @Test
    fun `a revision says by how much`() {
        tap("form")
        TouchTrace.wordEnded()
        tap("my")
        val revision = runBlocking { provider.revisionBefore(Subtype.DEFAULT, content("I got a letter form ", "my")) }
        assertEquals("from", revision?.revised)
        val mixUp = assertNotNull(TrialReasons.ofRevision("form", "from"))
        assertEquals(TrialReasons.MIX_UP, mixUp.by)
        assertTrue(mixUp.nats >= mixUp.limit)
        assertNull(TrialReasons.ofRevision("form", "firm"))
    }

    @Test
    fun `a revision without a sum says what it was made by`() {
        assertEquals(TrialReasons.NAME, revisionBy("I moved to ", "new", "york", nextWritten = "York"))
        assertEquals(TrialReasons.PAIR, revisionBy("Hello, ", "were", "going"))
    }

    /** What the word [typed] after [before] is revised by once [next] is typed, written as [nextWritten]. */
    private fun revisionBy(before: String, typed: String, next: String, nextWritten: String? = null): String? {
        tap(typed)
        TouchTrace.wordEnded()
        tap(next)
        val revision = runBlocking {
            provider.revisionBefore(Subtype.DEFAULT, content("$before$typed ", next), nextWritten)
        }
        return TrialReasons.ofRevision(typed, assertNotNull(revision, "$typed $next").revised)?.by
    }

    @Test
    fun `only the last words are kept, and nothing of another field or with the log off`() {
        for (i in 0..40) TrialReasons.begin("w$i", "")
        assertNull(of("", "w0"))
        assertNotNull(of("", "w40"))
        TouchTrace.forget()
        assertNull(of("", "w40"))
        TrialReasons.isOn = false
        space("Can you ", "chekc")
        assertNull(of("Can you ", "chekc"))
    }

    @Test
    fun `a word is found whatever its capitals and apostrophe`() {
        TrialReasons.begin("don't", "I ")
        TrialReasons.takenBackBefore("don't")
        assertTrue(assertNotNull(of("I ", "Don’t")).isTakenBackBefore)
        assertTrue(assertNotNull(of("I ", "DON'T")).isTakenBackBefore)
    }
}
