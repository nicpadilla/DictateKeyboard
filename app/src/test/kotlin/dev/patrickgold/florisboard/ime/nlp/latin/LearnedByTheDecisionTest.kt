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
import dev.patrickgold.florisboard.ime.nlp.WordOrigin
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What English remembers of the words it left alone, and what a word remembered does to the next decision about it. */
class LearnedByTheDecisionTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val host = ShippedHost(prefs)

    /** The words whose change the user took back (`UndoneCorrections.tookBack`). */
    private val tookBack = HashSet<String>()
    private val provider = LatinLanguageProvider(object : LatinLanguageProvider.Host by host {
        override suspend fun tookBack(lang: String, typed: String): Boolean = lang == "en" && typed in tookBack
    })
    private val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.reset()
    }

    /** Types [word] letter by letter, each tap in the middle of its key; returns what Space would write, or null. */
    private fun type(
        before: String,
        word: String,
        subtype: Subtype = Subtype.DEFAULT,
        isPrivate: Boolean = false,
    ): String? {
        TouchTrace.reset()
        var taken: String? = null
        for (end in 1..word.length) {
            val i = EvalKeyboard.layout.indexOf(word[end - 1])
            TouchTrace.pendingTap(EvalKeyboard.layout.centreX(i), EvalKeyboard.layout.centreY(i))
            TouchTrace.commit(word[end - 1].toString())
            taken = judge(before, word.take(end), subtype, isPrivate)
        }
        return taken
    }

    private fun judge(before: String, word: String, subtype: Subtype, isPrivate: Boolean): String? {
        val text = before + word
        val composing = EditorRange(before.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(subtype, content, provider.maxCandidates, true, isPrivate) }
            .firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
    }

    private fun isLearned(word: String, subtype: Subtype = Subtype.DEFAULT, trusted: Boolean = false): Boolean =
        runBlocking {
            provider.learnTypedWord(
                subtype, word, WordOrigin.TYPED, TouchTrace.pointsFor(word), isPrivateSession = false, weight = 1,
                trustedByUser = trusted,
            )
        }.learned

    @Test
    fun `a word that looks like no slip is learned, one that may be a slip is not`() {
        // One letter from `drake`, and yet no slip: nobody means that after "a beer from".
        assertNull(type("I ordered a ", "fernet"))
        assertTrue(isLearned("fernet"))
        // Space leaves it alone, torn between `broad` and `bread`; but a word it is not.
        assertNull(type("", "briad"))
        assertFalse(isLearned("briad"))
    }

    @Test
    fun `a slip left standing at the start is not learned`() {
        // With no words before it, Space keeps its hands off; that is no reason to leave it alone the next time.
        assertNull(type("", "pround"))
        assertFalse(isLearned("pround"))
        assertEquals("proud", type("We are very ", "pround"))
        // A name is learned there as anywhere.
        assertNull(type("", "szymanska"))
        assertTrue(isLearned("szymanska"))
    }

    @Test
    fun `the verdict is found although the next word is being typed`() {
        type("I ordered a ", "fernet")
        val taps = TouchTrace.pointsFor("fernet")
        type("I ordered a fernet ", "befpre")
        val learned = runBlocking {
            provider.learnTypedWord(Subtype.DEFAULT, "fernet", WordOrigin.TYPED, taps, false, 1, false)
        }
        assertTrue(learned.learned)
    }

    @Test
    fun `what the user put back is learned, whatever it looks like`() {
        type("", "briad")
        assertTrue(isLearned("briad", trusted = true))
    }

    @Test
    fun `a misspelling left standing where Space may change nothing is not learned`() {
        // A field for names, addresses or code takes the mark off the correction, so the word ends as typed.
        val misspelled = mapOf(
            "hte" to "the", "wiht" to "with", "waht" to "what", "jsut" to "just", "ahve" to "have", "nto" to "not",
            "tommorow" to "tomorrow", "thats" to "that's", "didnt" to "didn't", "ive" to "I've", "befpre" to "before",
        )
        for ((typed, meant) in misspelled) {
            assertEquals(meant, type("I think ", typed))
            assertFalse(isLearned(typed), "`$typed`")
            assertEquals(meant, type("I think ", typed), "and the next time it is corrected as before")
        }
    }

    @Test
    fun `a misspelling the corrector was not asked about is not learned`() {
        // The word ended before its answer was there.
        for (typed in listOf("hte", "wiht", "tommorow", "Jsut")) {
            TouchTrace.reset()
            assertFalse(isLearned(typed), "`$typed`")
        }
        // With autocorrect off no table is asked while typing.
        runBlocking { prefs.suggestion.autoCorrect.set(false) }
        try {
            for (typed in listOf("absould", "accomidations", "hte")) {
                assertNull(type("I think ", typed))
                assertFalse(isLearned(typed), "`$typed`")
            }
            assertNull(type("I ordered a ", "fernet"))
            assertTrue(isLearned("fernet"))
        } finally {
            runBlocking { prefs.suggestion.autoCorrect.reset() }
        }
    }

    @Test
    fun `a word kept from a change goes on being counted`() {
        for (word in listOf("hte", "befpre")) {
            type("I think ", word)
            assertTrue(isLearned(word, trusted = true))
            tookBack += word
            type("I think ", word)
            assertTrue(isLearned(word), "`$word` was meant the last time")
        }
    }

    @Test
    fun `a word written before is changed less readily`() {
        val slip = "claessen" // one letter from `classes`
        fun confidence(): Double {
            type("I met ", slip)
            return provider.lastDecision!!.confidence
        }
        val never = confidence()
        host.learned.noteWord(slip, slip, "en", 1)
        val once = confidence()
        host.learned.noteWord(slip, slip, "en", 1)
        val twice = confidence()
        assertTrue(never > once + 2, "$never, $once")
        assertEquals(once, twice, "how often says no more")
    }

    @Test
    fun `an own word is written without the capital of the place it was typed in`() {
        for ((third, before) in listOf("Rclone" to "", "RCLONE" to "WE USE ")) {
            host.learned.clear()
            repeat(2) {
                assertNull(type("we use ", "rclone"))
                assertTrue(isLearned("rclone"))
            }
            type(before, third)
            val outcome = runBlocking {
                provider.learnTypedWord(Subtype.DEFAULT, third, WordOrigin.TYPED, null, isPrivateSession = false)
            }
            assertTrue(outcome.readyForPromotion)
            assertEquals("rclone", outcome.word, "what goes into the dictionary")
            host.learned.promote(outcome.word, outcome.entryId, "en-US")
            assertEquals("rclone", type("we use ", "rclpne"))
            assertEquals("Rclone", type("", "Rclpne"))
        }
    }

    @Test
    fun `German does not ask what English made of a word`() {
        type("We met ", "befpre")
        assertFalse(isLearned("befpre"), "it is `before`")
        // Nothing German is one letter from it, which is all that its own test asks.
        TouchTrace.reset()
        assertTrue(isLearned("befpre", german))
    }

    @Test
    fun `nothing is kept of what is typed in private, nor with word learning off`() {
        // The corrector answers for the first, the table of misspellings for the others.
        for ((typed, meant) in listOf("befpre" to "before", "recieve" to "receive", "wiht" to "with")) {
            assertEquals(meant, type("I left ", typed, isPrivate = true), "it is corrected all the same")
            assertNull(provider.slipOddsSeen.of(typed), typed)
        }
        runBlocking { prefs.suggestion.learnTypedWords.set(false) }
        try {
            type("I left ", "befpre")
            assertNull(provider.slipOddsSeen.of("befpre"))
        } finally {
            runBlocking { prefs.suggestion.learnTypedWords.reset() }
        }
        type("I left ", "befpre")
        assertNotNull(provider.slipOddsSeen.of("befpre"))
    }

    @Test
    fun `only the last words are kept`() {
        val recent = RecentSlipOdds()
        recent.note("first", 1.0)
        recent.note("second", 2.0)
        repeat(14) { recent.note("word$it", 0.0) }
        recent.note("first", 3.0)
        recent.note("last", 0.0)
        assertEquals(3.0, recent.of("first"), "judged again, it is a recent one again")
        assertNull(recent.of("second"))
        assertNull(recent.of("never"))
    }
}
