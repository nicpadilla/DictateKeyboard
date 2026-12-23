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

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The rules of [CorrectionReaders] on their own; `ReaderMergeEvalTest` and `PrefixSlipEvalTest` measure what
 * they are worth.
 */
class CorrectionReadersTest {

    // ── merge: the fixes of both readers (issue #381, step 3) ─────────────────────────────────────

    @Test
    fun theStringReaderGetsTheLastSlotEvenWhenTheBeamFilledAll() {
        assertEquals(listOf("growl", "heidi", "hello"), CorrectionReaders.merge(listOf("growl", "heidi", "howl"), listOf("hello", "help"), 3))
    }

    @Test
    fun theBeamKeepsTheLead() {
        assertEquals("growl", CorrectionReaders.merge(listOf("growl"), listOf("hello", "help"), 3).first())
        assertEquals(listOf("growl"), CorrectionReaders.merge(listOf("growl", "heidi"), listOf("hello"), 1))
    }

    @Test
    fun emptySlotsAreFilledFromEitherReader() {
        assertEquals(listOf("growl", "hello", "help"), CorrectionReaders.merge(listOf("growl"), listOf("hello", "help"), 3))
        assertEquals(listOf("hello", "help"), CorrectionReaders.merge(emptyList(), listOf("hello", "help"), 3))
        assertEquals(listOf("growl", "heidi"), CorrectionReaders.merge(listOf("growl", "heidi"), emptyList(), 3))
    }

    @Test
    fun aWordBothReadersFoundIsOfferedOnceAndDoesNotCostTheBeamASlot() {
        assertEquals(listOf("a", "b", "c"), CorrectionReaders.merge(listOf("a", "b", "c"), listOf("a"), 3))
        assertEquals(listOf("a", "b", "x"), CorrectionReaders.merge(listOf("a", "b", "c"), listOf("b", "x"), 3))
    }

    // ── completions of a slip inside a half-typed word (issue #381, step 2) ───────────────────────

    // Sorted, as the index requires: "beau" before "because".
    private val words = arrayOf("beau", "because", "consent", "consequence", "consequences", "vera")
    private val freqs = intArrayOf(170, 250, 200, 190, 210, 180)
    private val index = TouchBeamDecoder.PrefixIndex(words, freqs)
    private val alphabet = words.flatMapTo(HashSet()) { it.asIterable() } + 'v' + 'd'

    private fun byString(typed: String) = CorrectionReaders.completionsByString(
        folded = typed, prefixIndex = index, alphabet = alphabet, maxCount = 5, sqDistance = { _, _ -> 1f },
        contextScore = { 0.0 },
    )

    @Test
    fun aSlipInsideTheTypedPrefixStillCompletes() {
        // One key over at the start, and one tap too many at the end: neither is a prefix of anything.
        assertEquals("because", byString("vecau").first())
        assertEquals("consequences", byString("conseqd").first())
    }

    @Test
    fun onlyWordsLongerThanWhatWasTypedAreCompletions() {
        // "beau" is one edit from "veau" but no longer than it: that is a fix, not a completion.
        assertTrue("beau" !in byString("veau"), byString("veau").toString())
    }

    @Test
    fun anIndexWithoutFrequenciesOffersNoCompletions() {
        val bare = TouchBeamDecoder.PrefixIndex(words)
        assertTrue(
            CorrectionReaders.completionsByString("vecau", bare, alphabet, 5, { _, _ -> 1f }, { 0.0 }).isEmpty(),
        )
    }

    @Test
    fun completionsAlternateTheStringReaderFirst() {
        assertEquals(listOf("s1", "t1", "s2", "t2", "t3"), CorrectionReaders.completions(listOf("t1", "t2", "t3"), listOf("s1", "s2")))
        assertEquals(listOf("x", "t2"), CorrectionReaders.completions(listOf("x", "t2"), listOf("x")))
    }

    private val freqOf = mapOf("vera" to 180, "because" to 250, "beau" to 170, "vega" to 175, "rare" to 130)

    @Test
    fun aCommonerCompletionTakesTheSecondSlot() {
        assertEquals(
            listOf("vera", "because", "beau", "vega"),
            CorrectionReaders.withCompletions(listOf("vera", "beau", "vega"), listOf("because")) { freqOf[it] ?: 0 },
        )
    }

    @Test
    fun aRarerCompletionFollowsTheFixes() {
        assertEquals(
            listOf("vera", "beau", "vega", "rare"),
            CorrectionReaders.withCompletions(listOf("vera", "beau", "vega"), listOf("rare")) { freqOf[it] ?: 0 },
        )
    }

    @Test
    fun theFirstFixNeverMoves() {
        // Even a completion commoner than every fix: the first fix is the one the silent swap is about.
        assertEquals("beau", CorrectionReaders.withCompletions(listOf("beau"), listOf("because")) { freqOf[it] ?: 0 }.first())
        assertEquals(listOf("because"), CorrectionReaders.withCompletions(emptyList(), listOf("because")) { freqOf[it] ?: 0 })
    }

    // ── What the English decision asks of the letters ([CorrectionDecision]) ─────────────────────────────

    /** Key distances on the measuring stand's QWERTY: beside each other 1, the keys above or below about 1.6. */
    private fun keySq(a: Char, b: Char): Float? {
        val (ax, ay) = EvalKeyboard.centres[a] ?: return null
        val (bx, by) = EvalKeyboard.centres[b] ?: return null
        return (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
    }

    @Test
    fun aWordCutShortIsReadAsTheWordsItBegins() {
        val words = TouchBeamDecoder.PrefixIndex(arrayOf("explain", "explains", "extend"), intArrayOf(236, 225, 220))
        val cutShort = CorrectionReaders.cutShort("explai", words, CorrectionReaders.CUT_SHORT_MAX)
        assertEquals(listOf("explain", "explains"), cutShort.map { it.first })
    }

    @Test
    fun aContractionIsNotACompletion() {
        // The apostrophe ends the composing word: completing `didn` there would write `didn't`, and then the `'t`
        // the typist goes on to type after it.
        val words = TouchBeamDecoder.PrefixIndex(arrayOf("didn't", "dinner"), intArrayOf(240, 230))
        assertEquals(emptyList(), CorrectionReaders.cutShort("didn", words, CorrectionReaders.CUT_SHORT_MAX))
        val dinner = CorrectionReaders.cutShort("dinne", words, CorrectionReaders.CUT_SHORT_MAX)
        assertEquals(listOf("dinner" to 230), dinner)
    }

    @Test
    fun aContractionsStemIsTold() {
        // `hadn` reads easily as `hand`, but it is how "hadn't" begins.
        val words = arrayOf("hadn't", "hand", "os's")
        val index = TouchBeamDecoder.PrefixIndex(words, intArrayOf(227, 244, 139))
        assertTrue(CorrectionReaders.beginsContraction("hadn", index))
        assertTrue(!CorrectionReaders.beginsContraction("hand", index), "a word, not a stem")
        // A possessive is no contraction: the dictionary's own `os's` must not keep `os` from being fixed.
        assertTrue(!CorrectionReaders.beginsContraction("os", index))
    }

    @Test
    fun aKeyPressMadeStaleStopsTheWalk() {
        val words = EvalKeyboard.readDict("en.json").keys.sorted().toTypedArray()
        val index = TouchBeamDecoder.PrefixIndex(words)
        val alphabet = words.flatMapTo(HashSet()) { it.asIterable() }
        var checks = 0
        val found = CorrectionReaders.distance2("intersetign", alphabet, index) { checks++ }
        assertTrue("interesting" in found)
        assertTrue(checks > 0, "the walk never asked whether it was still wanted")
        val stale = CancellationException("the next key press came")
        val thrown = assertFailsWith<CancellationException> {
            CorrectionReaders.distance2("intersetign", alphabet, index) { throw stale }
        }
        assertSame(stale, thrown)
    }

    @Test
    fun wordsDrawnOutOnPurposeAreTold() {
        for (word in listOf("pleaseee", "sorryyy", "gooood", "thanksss", "tiredddd", "amazinggg", "coool", "hiii")) {
            assertTrue(CorrectionReaders.isElongated(word), word)
        }
        for (word in listOf("suppprt", "committee", "bookkeeper", "pleasee", "sooner")) {
            assertTrue(!CorrectionReaders.isElongated(word), word)
        }
    }

    @Test
    fun typingSlipsAreTheEditsATypistMakes() {
        assertTrue(CorrectionReaders.isTypingSlip("teh", "the", ::keySq), "two neighbours swapped")
        assertTrue(CorrectionReaders.isTypingSlip("drea", "dream", ::keySq), "a letter missing")
        assertTrue(CorrectionReaders.isTypingSlip("eill", "will", ::keySq), "a neighbouring key")
        assertTrue(CorrectionReaders.isTypingSlip("stoat", "stout", ::keySq), "another vowel")
        assertTrue(CorrectionReaders.isTypingSlip("changee", "change", ::keySq), "a key pressed twice")
        assertTrue(!CorrectionReaders.isTypingSlip("jape", "ape", ::keySq), "a j beside nothing it explains")
        assertTrue(!CorrectionReaders.isTypingSlip("extentions", "extensions", ::keySq), "a key far away")
    }
}
