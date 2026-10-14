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

    // ── The decision: which reading leads, by which rule, how sure (keyboards project, phase 3) ─────────

    private val dict = mapOf(
        "ape" to 189, "change" to 246, "changes" to 242, "dread" to 191, "dream" to 237, "dreams" to 230,
        "explain" to 236, "explains" to 225, "extensions" to 204, "launch" to 200, "lunch" to 230,
        "outing" to 184, "putting" to 234, "sum" to 209, "summer" to 239, "summit" to 215,
    )
    private val dictWords = dict.keys.sorted().toTypedArray()
    private val dictIndex =
        TouchBeamDecoder.PrefixIndex(dictWords, IntArray(dictWords.size) { dict.getValue(dictWords[it]) })
    private val dictAlphabet = dict.keys.flatMapTo(HashSet()) { it.asIterable() } + "jt".toSet()

    /** Key distances on the measuring stand's QWERTY: beside each other 1, the keys above or below about 1.6. */
    private fun keySq(a: Char, b: Char): Float? {
        val (ax, ay) = EvalKeyboard.centres[a] ?: return null
        val (bx, by) = EvalKeyboard.centres[b] ?: return null
        return (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
    }

    private fun decide(
        typed: String,
        context: (String) -> Double = { 0.0 },
        touch: CorrectionReaders.TouchReading? = null,
        hasContext: Boolean = false,
    ): AutoCommitGate.Decision? {
        val reading = CorrectionReaders.byString(typed, dict, dictAlphabet, dictIndex, ::keySq, context, touch == null)
        return CorrectionReaders.decide(
            word = typed,
            folded = typed,
            freq = dict,
            alphabet = dictAlphabet,
            prefixIndex = dictIndex,
            touch = touch,
            stringTop = reading.words.firstOrNull(),
            distance1Empty = reading.distance1Empty,
            hadCandidatesBefore = dictIndex.rangeOf(typed) >= 0,
            mayUseSpelling = typed.length >= 4,
            mayComplete = typed.length >= 3,
            sqDistance = ::keySq,
            contextScore = context,
            hasContext = hasContext,
            tuning = tuning,
        )
    }

    private val tuning = CorrectionReaders.Tuning()

    private fun confident(
        decision: AutoCommitGate.Decision?,
        strength: AutoCorrectStrength = AutoCorrectStrength.BALANCED,
    ) = decision != null && decision.confidence >= tuning.threshold(strength, decision.hasContext)

    @Test
    fun aDroppedLastLetterIsReadAsTheWordItEnds() {
        val decision = decide("drea")
        assertEquals("dream", decision?.lead)
        assertEquals(AutoCommitGate.Path.SPELLING, decision?.path)
        assertTrue(confident(decision), "confidence ${decision?.confidence}")
    }

    @Test
    fun aKeyPressedTwiceBeatsANeighbourOneRowDown() {
        // `changes` is one slip away too (e above s), but a doubled key is the commoner slip.
        val decision = decide("changee")
        assertEquals("change", decision?.lead)
        assertTrue(confident(decision), "confidence ${decision?.confidence}")
    }

    @Test
    fun aWordCutShortIsCompletedWhenTheWordsBeforeExpectIt() {
        // Alone, `summ` reads most easily as `sum` with an m too many, and not clearly enough to be taken.
        val alone = decide("summ")
        assertEquals("sum", alone?.lead)
        assertTrue(!confident(alone), "confidence ${alone?.confidence}")
        // After "this", `summer` is what the typed letters were on their way to.
        val inContext = decide("summ", context = { if (it == "summer") 2.0 else 0.0 }, hasContext = true)
        assertEquals("summer", inContext?.lead)
        assertEquals(AutoCommitGate.Path.COMPLETION, inContext?.path)
        assertTrue(confident(inContext), "confidence ${inContext?.confidence}")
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
    fun aContractionsStemIsLeftAsTyped() {
        // `hadn` reads easily as `hand`, but it is how "hadn't" begins: the apostrophe typed next ends the composing
        // word, and a fix taken there would leave "hand't".
        val freq = mapOf("hadn't" to 227, "hand" to 244, "os's" to 139)
        fun index(of: Map<String, Int>) = of.keys.sorted().toTypedArray()
            .let { words -> TouchBeamDecoder.PrefixIndex(words, IntArray(words.size) { of.getValue(words[it]) }) }
        val withContraction = index(freq)
        assertTrue(CorrectionReaders.beginsContraction("hadn", withContraction))
        assertTrue(!CorrectionReaders.beginsContraction("hand", withContraction), "a word, not a stem")
        // A possessive is no contraction: the dictionary's own `os's` must not keep `os` from being fixed.
        assertTrue(!CorrectionReaders.beginsContraction("os", withContraction))

        val alphabet = freq.keys.flatMapTo(HashSet()) { it.asIterable() }
        fun decide(index: TouchBeamDecoder.PrefixIndex) = CorrectionReaders.decide(
            word = "hadn", folded = "hadn", freq = freq, alphabet = alphabet, prefixIndex = index, touch = null,
            stringTop = "hand", distance1Empty = false, hadCandidatesBefore = true, mayUseSpelling = true,
            mayComplete = true, sqDistance = ::keySq, contextScore = { 0.0 }, hasContext = false,
        )
        assertEquals(null, decide(withContraction))
        // Without the contraction in the dictionary the same letters are an ordinary slip of `hand`.
        assertEquals("hand", decide(index(freq - "hadn't"))?.lead)
    }

    @Test
    fun theBaseFormBeatsItsEndingsUnlessTheContextAsksForOne() {
        val cutShort = CorrectionReaders.cutShort("explai", dictIndex, CorrectionReaders.CUT_SHORT_MAX)
        assertEquals(listOf("explain", "explains"), cutShort.map { it.first })
        assertEquals("explain", decide("explai")?.lead)
        assertTrue(CorrectionReaders.leadsShorterCompletions("explain", cutShort) { 0.0 })
        assertTrue(!CorrectionReaders.leadsShorterCompletions("explains", cutShort) { 0.0 })
        assertTrue(
            CorrectionReaders.leadsShorterCompletions("explains", cutShort) { if (it == "explains") 2.0 else 0.0 },
        )
    }

    @Test
    fun theWordsBeforeDecideBetweenTwoSlips() {
        // An extra i beside the u, or an i for an a: frequency says lunch, "the rocket's" would say launch.
        assertEquals("lunch", decide("liunch")?.lead)
        assertEquals("launch", decide("liunch", context = { if (it == "launch") 2.0 else 0.0 })?.lead)
    }

    @Test
    fun aShortWordNoSlipExplainsIsKept() {
        // `ape` is `jape` without a j nowhere near the a: keeping the word as typed reads better.
        val decision = decide("jape")
        assertEquals("ape", decision?.lead)
        assertTrue(!confident(decision), "confidence ${decision?.confidence}")
    }

    @Test
    fun aLongWordOneFarKeyFromAWordIsStillCorrected() {
        // No taps, nothing starts with it, and a word of ten letters is rarely typed on purpose one key from another.
        val decision = decide("extentions")
        assertEquals("extensions", decision?.lead)
        assertEquals(AutoCommitGate.Path.CLASSIC, decision?.path)
        assertTrue(confident(decision), "confidence ${decision?.confidence}")
    }

    @Test
    fun noOtherReadingIsPutForwardOverTapsThatSupportTheirOwn() {
        // The taps read `outing`, cheaply enough to be within the per-tap budget.
        val touch = CorrectionReaders.TouchReading(listOf("outing"), topCost = 0.5f, scores = mapOf("outing" to 1.0))
        val alone = decide("puting", touch = touch)
        assertEquals("outing", alone?.lead)
        assertEquals(AutoCommitGate.Path.TOUCH, alone?.path)
        // "I keep putting": the words before make `putting` lead, but no rule vouches for it over the taps, so
        // nothing is put forward and Space leaves the word as typed; `putting` stays in the strip.
        val expected = { word: String -> if (word == "putting") 3.0 else 0.0 }
        assertEquals(null, decide("puting", context = expected, touch = touch, hasContext = true))
    }

    @Test
    fun aStricterStrengthTakesPartOfWhatALooserOneTakes() {
        for (hasContext in listOf(true, false)) {
            val (cautious, balanced, aggressive) = listOf(
                AutoCorrectStrength.CAUTIOUS, AutoCorrectStrength.BALANCED, AutoCorrectStrength.AGGRESSIVE,
            ).map { tuning.threshold(it, hasContext) }
            assertTrue(cautious > balanced && balanced > aggressive, "thresholds $cautious, $balanced, $aggressive")
        }
        // The decision itself does not depend on the strength, so the same leads are taken from stricter to looser.
        val decisions = listOf("drea", "changee", "summ", "explai", "liunch", "jape", "extentions", "puting")
            .mapNotNull { typed -> decide(typed)?.let { typed to it } }
        val taken = listOf(AutoCorrectStrength.CAUTIOUS, AutoCorrectStrength.BALANCED, AutoCorrectStrength.AGGRESSIVE)
            .map { level -> decisions.filter { confident(it.second, level) }.map { it.first }.toSet() }
        assertTrue(taken[1].containsAll(taken[0]) && taken[2].containsAll(taken[1]), "taken $taken")
        assertTrue(taken[2].size > taken[0].size, "the strengths make no difference here: $taken")
    }

    // ── Two edits away: the spelling-error model (keyboards project, phase 5) ───────────────────────────

    private val wide = mapOf("because" to 250, "become" to 240, "becomes" to 230, "cause" to 235, "beach" to 225)
    private val wideWords = wide.keys.sorted().toTypedArray()
    private val wideIndex =
        TouchBeamDecoder.PrefixIndex(wideWords, IntArray(wideWords.size) { wide.getValue(wideWords[it]) })
    private val wideAlphabet = wide.keys.flatMapTo(HashSet()) { it.asIterable() } + "r".toSet()

    private fun decideTwoEdits(
        typed: String,
        context: (String) -> Double = { 0.0 },
        points: FloatArray? = null,
        tuning: CorrectionReaders.Tuning = this.tuning,
        freq: Map<String, Int> = wide,
        mayUseSpelling: Boolean = true,
        touch: CorrectionReaders.TouchReading? = null,
        checkCancelled: () -> Unit = {},
    ): AutoCommitGate.Decision? {
        val index = if (freq === wide) {
            wideIndex
        } else {
            freq.keys.sorted().toTypedArray()
                .let { words -> TouchBeamDecoder.PrefixIndex(words, IntArray(words.size) { freq.getValue(words[it]) }) }
        }
        val alphabet = wideAlphabet + freq.keys.flatMap { it.asIterable() }
        val reading = CorrectionReaders.byString(typed, freq, alphabet, index, ::keySq, context, true)
        return CorrectionReaders.decide(
            word = typed, folded = typed, freq = freq, alphabet = alphabet, prefixIndex = index, touch = touch,
            stringTop = reading.words.firstOrNull(), distance1Empty = reading.distance1Empty,
            hadCandidatesBefore = index.rangeOf(typed) >= 0, mayUseSpelling = mayUseSpelling, mayComplete = true,
            sqDistance = ::keySq, contextScore = context, hasContext = true, tuning = tuning, points = points,
            layout = EvalKeyboard.layout.takeIf { points != null }, checkCancelled = checkCancelled,
        )
    }

    @Test
    fun aWordTwoEditsAwayLeadsWhereNothingCloserWouldBeTaken() {
        // `because` with two pairs of letters the wrong way round.
        val alone = decideTwoEdits("becuaes")
        assertEquals("because", alone?.lead)
        assertEquals(AutoCommitGate.Path.TWO_EDITS, alone?.path)
        assertTrue(!confident(alone), "two errors in seven letters, with nothing to back them: ${alone?.confidence}")
        val expected = decideTwoEdits("becuaes", context = { if (it == "because") 2.0 else 0.0 })
        assertTrue(confident(expected), "confidence ${expected?.confidence}")
        // Kept to the strip, the part proposed upstream: the lead is still put forward, Space decides elsewhere.
        assertEquals("because", decideTwoEdits("becuaes", tuning = tuning.copy(twoEditsAtSpace = false))?.lead)
    }

    @Test
    fun aSecondErrorAtATapNearTheMeantKeyCostsLittle() {
        // `because` with its u and a swapped, and the last tap on the r just beside the e.
        val typed = "becuasr"
        val taps = FloatArray(2 * typed.length) { i ->
            EvalKeyboard.centres.getValue(typed[i / 2]).let { if (i % 2 == 0) it.first else it.second }
        }
        val atCentres = decideTwoEdits(typed, points = taps)
        assertEquals("because", atCentres?.lead)
        assertTrue(!confident(atCentres), "at the r's centre: ${atCentres?.confidence}")
        val nearTheE = decideTwoEdits(typed, points = taps.copyOf().apply { this[2 * 6] = 2.55f })
        assertEquals(AutoCommitGate.Path.TWO_EDITS, nearTheE?.path)
        assertTrue(confident(nearTheE), "near the e: ${nearTheE?.confidence}")
    }

    @Test
    fun aCloserReadingThatWouldBeTakenIsNotWeighedAgainstWordsTwoEditsAway() {
        // `becuase` is one transposition from `because`: taken, and the search never runs.
        val decision = decideTwoEdits("becuase")
        assertEquals(AutoCommitGate.Path.SPELLING, decision?.path)
        assertTrue(confident(decision), "confidence ${decision?.confidence}")
    }

    @Test
    fun theSearchRunsOnlyWhereItsConditionsHold() {
        // The search checks for cancellation before it starts, so counting the checks tells whether it ran.
        fun searched(
            typed: String,
            tuning: CorrectionReaders.Tuning = this.tuning,
            freq: Map<String, Int> = wide,
            mayUseSpelling: Boolean = true,
            touch: CorrectionReaders.TouchReading? = null,
        ): Boolean {
            var checks = 0
            decideTwoEdits(typed, tuning = tuning, freq = freq, mayUseSpelling = mayUseSpelling, touch = touch) {
                checks++
            }
            return checks > 0
        }
        assertTrue(searched("becuaes"), "two pairs swapped, and nothing closer")
        assertTrue(!searched("becuase"), "a closer reading would be taken")
        assertTrue(
            !searched("becuaes", touch = CorrectionReaders.TouchReading(listOf("beach"), 0f, mapOf("beach" to 0.0))),
            "taps that support their own reading",
        )
        assertTrue(!searched("becuaes", mayUseSpelling = false), "a name in mid-sentence or a mixed-case token")
        assertTrue(!searched("becuaes", tuning = tuning.copy(twoEditMinLength = 8)), "shorter than the minimum")
        assertTrue(searched("becuaesbecua"), "twelve letters")
        assertTrue(!searched("becuaesbecuae"), "thirteen letters, longer than the walk is allowed")
        assertTrue(!searched("becuaes", freq = wide + ("becuaesque" to 130)), "the letters begin a word")
        assertTrue(!searched("becauseee"), "drawn out at the end")
        assertTrue(!searched("beecaaause"), "three of a vowel")
        assertTrue(searched("becccause"), "three of a consonant inside: as often a slip")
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
            CorrectionReaders.TwoEditWords("intersetign", alphabet, index) { throw stale }.words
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
    fun aWordTwoEditsAwayThatSoundsLikeTheTypedOneIsDiscounted() {
        // `phonetic` sounds like `fonetic`; `frenetic` does not.
        val freq = mapOf("phonetic" to 250, "frenetic" to 130)
        val plain = decideTwoEdits("fonetic", freq = freq, tuning = tuning.copy(soundAlikeBonus = 0.0))
        val discounted = decideTwoEdits("fonetic", freq = freq)
        assertEquals("phonetic", plain?.lead)
        assertEquals("phonetic", discounted?.lead)
        assertEquals(AutoCommitGate.Path.TWO_EDITS, discounted?.path)
        assertEquals(plain!!.score + tuning.soundAlikeBonus, discounted!!.score, 1e-9)
        assertEquals(plain.rival, discounted.rival, 1e-9)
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
        assertTrue(CorrectionReaders.isDoubledLetter("changee", "change"))
        assertTrue(!CorrectionReaders.isDoubledLetter("liunch", "lunch"))
    }
}
