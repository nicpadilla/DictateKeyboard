/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.dictionary.UndoneCorrectionsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The memory of corrections the user took back (keyboards phase 4b). */
class UndoneCorrectionsTest {

    @Test
    fun aCompoundUndoStillAllowsTheEndingElsewhere() {
        val undone = UndoneCorrections()
        undone.note("en", "long-trem", "long-term", learningAllowed = true)
        fun offer(text: String) = undone.withoutUndoneAutoCommit(
            strip("term", "team"), "en", "trem", withStored = true, textBeforeCursor = text,
        ).first()
        assertFalse(offer("A long-trem").isEligibleForAutoCommit)
        assertEquals("term", offer("A long-trem").text)
        assertFalse(offer("Long-trem").isEligibleForAutoCommit)
        assertTrue(offer("A short-trem").isEligibleForAutoCommit)
        assertTrue(offer("A trem").isEligibleForAutoCommit)
        undone.forget("en", "long-trem", "long-term")
        assertTrue(offer("A long-trem").isEligibleForAutoCommit)
        assertEquals("long-term", undone.pickedAfterUndo("en", "Long-trem"))
        undone.forgetTyped("en", "long-trem")
        assertNull(undone.pickedAfterUndo("en", "long-trem"))
    }

    @Test
    fun `a correction taken back where learning is allowed is kept for the session and stored`() {
        val undone = UndoneCorrections()
        assertFalse(undone.contains("en", "yurt", "hurt", withStored = false))
        assertTrue(undone.note("en", "yurt", "hurt", learningAllowed = true), "to be stored")
        assertTrue(undone.contains("en", "yurt", "hurt", withStored = false))
        undone.endField()
        assertTrue(undone.contains("en", "yurt", "hurt", withStored = false), "outlives the field")
    }

    @Test
    fun `a correction taken back where nothing may be learned lasts only as long as the field`() {
        val undone = UndoneCorrections()
        assertFalse(undone.note("en", "yurt", "hurt", learningAllowed = false), "never stored")
        assertTrue(undone.contains("en", "yurt", "hurt", withStored = false), "kept while the field lasts")
        undone.endField()
        assertFalse(undone.contains("en", "yurt", "hurt", withStored = true), "gone with the field")
    }

    @Test
    fun `a change of case alone is never stored`() {
        val undone = UndoneCorrections()
        assertFalse(undone.note("en", "i", "I", learningAllowed = true))
        assertFalse(undone.note("en", "may", "May", learningAllowed = true))
        assertTrue(undone.contains("en", "i", "I", withStored = false), "but kept in memory for the session")
        assertTrue(undone.contains("en", "may", "May", withStored = false))
    }

    @Test
    fun `an apostrophe the pairs put back is held for the session but never stored`() {
        // A restore of `were`→`we're` from the strip (keyboards project, apostrophe pairs): one stray tap must not
        // switch so common a fix off for good.
        val undone = UndoneCorrections()
        assertFalse(undone.note("en", "were", "we're", learningAllowed = true), "not stored")
        assertTrue(undone.contains("en", "were", "we're", withStored = false), "but held for the session")
        undone.endField()
        assertTrue(undone.contains("en", "were", "we're", withStored = false), "past the field")
        assertFalse(undone.note("en", "Ill", "I'll", learningAllowed = true), "with the pronoun's capital")
        assertFalse(undone.note("en", "its", "it’s", learningAllowed = true), "with a curly apostrophe")
        assertFalse(undone.note("en", "were", "we're", learningAllowed = false), "nor where nothing may be learned")
        // Hardly anybody means `cant` as a word: who takes `can't` back writes it so, and will again tomorrow.
        assertTrue(undone.note("en", "cant", "can't", learningAllowed = true))
        assertTrue(undone.note("en", "Wont", "Won’t", learningAllowed = true))
        assertTrue(undone.note("en", "lets", "let's", learningAllowed = true))
        // A mix-up is a matter of the sentence as well.
        assertFalse(undone.note("en", "form", "from", learningAllowed = true))
        assertTrue(undone.contains("en", "form", "from", withStored = false), "but held for the session")
        assertFalse(undone.note("en", "On", "In", learningAllowed = true))
        assertTrue(undone.contains("en", "on", "in", withStored = false))
        assertFalse(undone.contains("en", "in", "on", withStored = false))
        assertFalse(undone.note("en", "in", "on", learningAllowed = true))
        // Every other undo is stored as before: another apostrophe, another word for a pair's word, another language.
        assertTrue(undone.note("en", "dont", "don't", learningAllowed = true))
        assertTrue(undone.note("en", "were", "where", learningAllowed = true))
        assertTrue(undone.note("de", "hell", "he'll", learningAllowed = true))
    }

    @Test
    fun `accents put on are held for the session but never stored`() {
        // Polish `ze` is a word as well as `że` without its accent, and the words around it decide which is meant.
        val undone = UndoneCorrections()
        assertFalse(undone.note("pl", "ze", "że", learningAllowed = true))
        assertTrue(undone.contains("pl", "ze", "że", withStored = false), "but held for the session")
        assertFalse(undone.note("fr", "a", "à", learningAllowed = true))
        assertTrue(undone.note("pl", "kot", "kto", learningAllowed = true), "another word is stored as before")
        assertTrue(undone.note("de", "schon", "schön", learningAllowed = true), "as in a language that keeps accents apart")
    }

    @Test
    fun `only the pair that was taken back is remembered`() {
        val undone = UndoneCorrections()
        undone.note("en", "yurt", "hurt", learningAllowed = true)
        assertFalse(undone.contains("en", "yurt", "your", withStored = false), "another correction of the same word")
        assertFalse(undone.contains("en", "burt", "hurt", withStored = false), "the same correction of another word")
        assertFalse(undone.contains("en", "hurt", "yurt", withStored = false), "the pair turned round")
    }

    @Test
    fun `a pair is matched without regard to case`() {
        val undone = UndoneCorrections()
        // Taken back at the start of a sentence, where the capital was the keyboard's own.
        undone.note("en", "Monzo", "Mono", learningAllowed = true)
        assertTrue(undone.contains("en", "monzo", "mono", withStored = false), "the same refusal mid-sentence")
        assertTrue(undone.contains("en", "MONZO", "MONO", withStored = false), "and in capitals")
    }

    @Test
    fun `capitals refused in a sentence are refused at the start of the next one as well`() {
        val undone = UndoneCorrections()
        undone.note("en", "nasa", "NASA", learningAllowed = true)
        assertTrue(undone.contains("en", "Nasa", "NASA", withStored = false))
        undone.note("en", "Ipad", "iPad", learningAllowed = true)
        assertTrue(undone.contains("en", "ipad", "iPad", withStored = false), "and the other way round")
        assertFalse(undone.contains("en", "nASA", "NASA", withStored = false), "no other spelling")
    }

    @Test
    fun `a change of case alone is matched exactly`() {
        val undone = UndoneCorrections()
        undone.note("en", "i", "I", learningAllowed = true)
        assertTrue(undone.contains("en", "i", "I", withStored = false))
        assertFalse(undone.contains("en", "i", "in", withStored = false), "a correction of the same word")
        // Folded, both of these would read `may`→`may`: the opposite change of case must stay free.
        undone.note("en", "may", "May", learningAllowed = true)
        assertFalse(undone.contains("en", "May", "may", withStored = false), "the opposite change is not refused")
    }

    @Test
    fun `languages are kept apart`() {
        val undone = UndoneCorrections()
        undone.note("en", "wend", "end", learningAllowed = true)
        assertFalse(undone.contains("de", "wend", "end", withStored = false))
    }

    @Test
    fun `private undo and pick never read or erase the ordinary refusal`() {
        val ordinary = UndoneCorrectionsStore.forSession(incognito = false)
        val private = UndoneCorrectionsStore.forSession(incognito = true)
        val typed = "tehh"
        try {
            ordinary.note("en", typed, "the", learningAllowed = true)
            assertFalse(private.tookBack("en", typed, withStored = true))
            private.note("en", typed, "the", learningAllowed = false)
            assertTrue(private.contains("en", typed, "the", withStored = false))
            assertFalse(private.forget("en", typed, "the", learningAllowed = false))
            assertFalse(private.tookBack("en", typed, withStored = true))
            private.note("en", typed, "the", learningAllowed = false)
            UndoneCorrectionsStore.endField()
            assertFalse(private.tookBack("en", typed, withStored = true))
            assertTrue(ordinary.tookBack("en", typed, withStored = true))
        } finally {
            ordinary.forget("en", typed, "the")
            UndoneCorrectionsStore.endField()
        }
    }

    @Test
    fun `a pick with learning off forgets only the current field and never requests a disk change`() {
        val undone = UndoneCorrections()
        undone.replaceStored(listOf(Triple("en", "yurt", "hurt")))
        undone.note("en", "wend", "end", learningAllowed = true)
        undone.note("en", "thr", "the", learningAllowed = false)
        for ((typed, corrected) in listOf("yurt" to "hurt", "wend" to "end", "thr" to "the")) {
            assertFalse(undone.forget("en", typed, corrected, learningAllowed = false))
        }
        assertTrue(undone.contains("en", "yurt", "hurt", withStored = true))
        assertTrue(undone.contains("en", "wend", "end", withStored = false))
        assertFalse(undone.contains("en", "thr", "the", withStored = true))
    }

    @Test
    fun `pairs from earlier sessions count only while learning is on`() {
        val undone = UndoneCorrections()
        undone.replaceStored(listOf(Triple("en", "Strava", "Strata")))
        assertTrue(undone.contains("en", "Strava", "Strata", withStored = true))
        assertFalse(undone.contains("en", "Strava", "Strata", withStored = false))
    }

    @Test
    fun `a new read of the store replaces the old one and leaves the memory alone`() {
        val undone = UndoneCorrections()
        undone.note("en", "yurt", "hurt", learningAllowed = true)
        undone.replaceStored(listOf(Triple("en", "Strava", "Strata")))
        undone.replaceStored(emptyList())
        assertFalse(undone.contains("en", "Strava", "Strata", withStored = true))
        assertTrue(undone.contains("en", "yurt", "hurt", withStored = true))
    }

    @Test
    fun `picking the correction from the strip forgets it everywhere it was held`() {
        val undone = UndoneCorrections()
        undone.note("en", "yurt", "hurt", learningAllowed = true)
        undone.note("en", "wend", "end", learningAllowed = false)
        undone.replaceStored(listOf(Triple("en", "Strava", "Strata")))
        assertTrue(undone.forget("en", "yurt", "hurt"), "this session's")
        assertTrue(undone.forget("en", "wend", "end"), "this field's")
        // In any case, as the strip offers it: the store's copy goes too, so the store is told to delete it.
        assertTrue(undone.forget("en", "strava", "strata"), "an earlier session's")
        for ((typed, corrected) in listOf("yurt" to "hurt", "wend" to "end", "Strava" to "Strata")) {
            assertFalse(undone.contains("en", typed, corrected, withStored = true), "$typed→$corrected")
        }
        assertFalse(undone.forget("en", "teh", "the"), "nothing to forget, nothing for the store to do")
    }

    @Test
    fun `a word the keyboard forgets is corrected again`() {
        val undone = UndoneCorrections()
        undone.note("en", "wrok", "work", learningAllowed = true)
        undone.note("en", "Wrok", "Work", learningAllowed = false)
        undone.note("en", "yurt", "hurt", learningAllowed = true)
        undone.note("de", "wrok", "work", learningAllowed = true)
        undone.replaceStored(listOf(Triple("en", "wrok", "wrong"), Triple("en", "dodn’t", "didn’t")))
        undone.forgetTyped("en", "Wrok")
        assertFalse(undone.tookBack("en", "wrok", withStored = true), "in any case, and whatever it was changed into")
        assertTrue(undone.contains("en", "yurt", "hurt", withStored = false), "another word stays")
        assertTrue(undone.contains("de", "wrok", "work", withStored = false), "and the same word in another language")
        assertTrue(undone.tookBack("en", "dodn't", withStored = true))
        undone.forgetTyped("en", "dodn’t")
        assertFalse(undone.tookBack("en", "dodn't", withStored = true), "with either apostrophe")
        // Learned words are filed without accents where the dictionary is read without them.
        undone.note("pl", "żolty", "żółw", learningAllowed = true)
        undone.forgetTyped("pl", "zolty")
        assertFalse(undone.tookBack("pl", "żolty", withStored = false))
    }

    @Test
    fun aLateReadCannotBringBackAnUndoAfterAPick() {
        val undone = UndoneCorrections()
        val late = listOf(Triple("en", "wrok", "work"), Triple("en", "wrok", "wrong"), Triple("de", "wrok", "work"))
        undone.note("en", "wrok", "work", learningAllowed = true)
        assertTrue(undone.forget("en", "Wrok", "Work"))
        undone.replaceStored(late)
        assertFalse(undone.contains("en", "wrok", "work", withStored = true))
        assertTrue(undone.contains("en", "wrok", "wrong", withStored = true))
        assertTrue(undone.contains("de", "wrok", "work", withStored = true))
        undone.note("en", "wrok", "work", learningAllowed = true)
        undone.replaceStored(emptyList())
        assertTrue(undone.contains("en", "wrok", "work", withStored = true))
        undone.forget("en", "wrok", "work")
        undone.clear()
        undone.replaceStored(late)
        assertTrue(undone.contains("en", "wrok", "work", withStored = true))
    }

    @Test
    fun `forget everything empties the session, the field and what was read from the store`() {
        val undone = UndoneCorrections()
        undone.note("en", "yurt", "hurt", learningAllowed = true)
        undone.note("en", "i", "I", learningAllowed = true)
        undone.note("en", "wend", "end", learningAllowed = false)
        undone.replaceStored(listOf(Triple("en", "Strava", "Strata")))
        undone.clear()
        for ((typed, corrected) in listOf("yurt" to "hurt", "i" to "I", "wend" to "end", "Strava" to "Strata")) {
            assertFalse(undone.contains("en", typed, corrected, withStored = true), "$typed→$corrected")
        }
    }

    @Test
    fun keepIfAndHaveSeparateWhenBothCanReplaceOf() {
        for (learning in listOf(true, false)) {
            val undone = UndoneCorrections()
            assertFalse(undone.note("en", "Of", "If", learning))
            assertTrue(undone.tookBack("en", "of", withStored = true, proposed = "if"))
            assertFalse(undone.tookBack("en", "of", withStored = true, proposed = "have"))
            assertFalse(undone.tookBack("en", "if", withStored = true, proposed = "of"))
            assertFalse(undone.note("en", "if", "of", learning))
            undone.endField()
            assertEquals(learning, undone.tookBack("en", "if", withStored = true, proposed = "of"))
            assertEquals(learning, undone.tookBack("en", "of", withStored = true, proposed = "if"))
        }
    }

    @Test
    fun keepTheTwoAlternativesToTheirSeparate() {
        for (learning in listOf(true, false)) {
            val undone = UndoneCorrections()
            assertFalse(undone.note("en", "Their", "They’re", learning))
            assertTrue(undone.tookBack("en", "their", withStored = true))
            assertTrue(undone.tookBack("en", "their", withStored = true, proposed = "they're"))
            assertFalse(undone.tookBack("en", "their", withStored = true, proposed = "There"))
            assertTrue(undone.tookBack("en", "their", withStored = true, proposed = "theirs"))
            assertFalse(undone.note("en", "they’re", "their", learning))
            assertFalse(undone.tookBack("en", "They're", withStored = true, proposed = "there"))
            assertFalse(undone.note("en", "their", "there", learning))
            assertTrue(undone.tookBack("en", "their", withStored = true, proposed = "there"))
            undone.endField()
            assertEquals(learning, undone.tookBack("en", "their", withStored = true, proposed = "there"))
        }
        val undone = UndoneCorrections()
        undone.note("en", "thr", "the", learningAllowed = true)
        assertTrue(undone.tookBack("en", "thr", withStored = true, proposed = "three"))
    }

    @Test
    fun `a word is known to be meant once any change of it was taken back`() {
        val undone = UndoneCorrections()
        undone.note("en", "thr", "the", learningAllowed = true)
        assertTrue(undone.tookBack("en", "Thr", withStored = false), "in any case")
        assertFalse(undone.tookBack("en", "the", withStored = false), "not the word it was changed into")
        assertFalse(undone.tookBack("en", "th", withStored = false), "nor one it begins with")
        assertFalse(undone.tookBack("de", "thr", withStored = false), "nor in another language")
        // A capital refused says nothing about another word.
        undone.note("en", "may", "May", learningAllowed = true)
        assertFalse(undone.tookBack("en", "may", withStored = false))
        // The field's and the store's count where they count for a pair.
        undone.note("en", "hone", "home", learningAllowed = false)
        assertTrue(undone.tookBack("en", "hone", withStored = false))
        undone.endField()
        assertFalse(undone.tookBack("en", "hone", withStored = false))
        undone.replaceStored(listOf(Triple("en", "Strava", "Strata")))
        assertTrue(undone.tookBack("en", "strava", withStored = true))
        assertFalse(undone.tookBack("en", "strava", withStored = false))
    }

    private fun strip(autoCommit: String, vararg others: String): List<SuggestionCandidate> =
        listOf(WordSuggestionCandidate(autoCommit, isEligibleForAutoCommit = true)) + others.map { WordSuggestionCandidate(it) }

    @Test
    fun `the strip no longer marks a correction that was taken back, and still offers the word`() {
        val undone = UndoneCorrections()
        undone.note("en", "yurt", "hurt", learningAllowed = false)
        val shown = undone.withoutUndoneAutoCommit(strip("hurt", "yurts", "your"), "en", "yurt", withStored = false)
        assertEquals(listOf("hurt", "yurts", "your"), shown.map { it.text.toString() })
        assertNull(shown.firstOrNull { it.isEligibleForAutoCommit }, "nothing left for Space to take")
    }

    @Test
    fun `the strip is left as it was for any other word or correction`() {
        val undone = UndoneCorrections()
        undone.note("en", "yurt", "hurt", learningAllowed = true)
        val forTeh = strip("the", "tea")
        assertSame(forTeh, undone.withoutUndoneAutoCommit(forTeh, "en", "teh", withStored = false))
        val other = strip("your", "hurt")
        assertSame(other, undone.withoutUndoneAutoCommit(other, "en", "yurt", withStored = false), "another fix of it")
    }

    @Test
    fun `there is nothing to remember without a word or without a change`() {
        val undone = UndoneCorrections()
        assertFalse(undone.note("en", "", "hurt", learningAllowed = true))
        assertFalse(undone.note("en", "yurt", " ", learningAllowed = true))
        assertFalse(undone.note("en", "hurt", "hurt", learningAllowed = true))
        assertNull(UndoneCorrections.keyOf("en", "hurt", "hurt"))
        assertFalse(undone.contains("en", "", "", withStored = true))
    }

    @Test
    fun `the kind of apostrophe makes no difference`() {
        for ((kept, asked) in listOf("dodn’t" to "dodn't", "dodn't" to "dodn’t")) {
            val undone = UndoneCorrections()
            undone.note("en", kept, "didn’t", learningAllowed = true)
            assertTrue(undone.tookBack("en", asked, withStored = false), "$asked, kept as $kept")
            assertTrue(undone.contains("en", asked, "didn't", withStored = false))
            assertTrue(undone.forget("en", asked, "didn't"), "picked from the strip after all")
            assertFalse(undone.tookBack("en", kept, withStored = false))
        }
        val undone = UndoneCorrections()
        undone.replaceStored(listOf(Triple("en", "dodn’t", "didn’t")))
        assertTrue(undone.tookBack("en", "Dodn't", withStored = true))
    }
}
