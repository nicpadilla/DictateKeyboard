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
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the user's typing teaches reaches the English corrector's own decision ([LatinLanguageProvider.suggest]), on the
 * shipped word list and tables (keyboards project, phase 8): the word pairs they wrote, and where their taps land.
 */
class LearnedStateTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    // The decoder needs a keyboard; the evaluation's own stands in for one, at one pixel a key width.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.reset()
    }

    private fun content(prefix: String, word: String): EditorContent {
        val text = prefix + word
        val range = EditorRange(prefix.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    private fun strip(provider: LatinLanguageProvider, prefix: String, word: String): List<SuggestionCandidate> =
        runBlocking { provider.suggest(Subtype.DEFAULT, content(prefix, word), provider.maxCandidates, true, true) }

    /** What Space takes for [word] after [prefix], or null. */
    private fun taken(provider: LatinLanguageProvider, prefix: String, word: String): String? =
        strip(provider, prefix, word).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    private fun withLearningOff(block: () -> Unit) {
        val was = prefs.suggestion.learnTypedWords.get()
        runBlocking { prefs.suggestion.learnTypedWords.set(false) }
        try {
            block()
        } finally {
            runBlocking { prefs.suggestion.learnTypedWords.set(was) }
        }
    }

    @Test
    fun `a pair's score grows with its sightings, from the minimum, up to the cap`() {
        val tuning = CorrectionReaders.Tuning()
        val score = LatinLanguageProvider.learnedPairScore(mapOf("shirt" to 2, "pants" to 1, "hat" to 50), tuning)
        assertTrue(abs(score("shirt") - tuning.learnedPairWeight * ln(3.0)) < 1e-9)
        assertEquals(0.0, score("pants"), "seen once: below the minimum")
        assertEquals(tuning.learnedPairCap, score("hat"))
        assertEquals(0.0, score("coat"))
        val fromOne = LatinLanguageProvider.learnedPairScore(mapOf("pants" to 1), tuning.copy(learnedPairMinCount = 1))
        assertTrue(fromOne("pants") > 0.0, "from one sighting, when the minimum allows it")
        assertEquals(0.0, fromOne("coat"))
    }

    /** A provider on [host] with the user's pairs weighed in correction, which they are not as shipped. */
    private fun withPairs(host: LatinLanguageProvider.Host) =
        LatinLanguageProvider(host).apply { tuning = tuning.copy(learnedPairsInCorrection = true) }

    @Test
    fun `pairs are weighed in correction only when turned on, and feed next-word prediction either way`() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        assertFalse(provider.tuning.learnedPairsInCorrection, "off as shipped")
        repeat(2) { host.learned.notePair("blue", "shirt", "en") }
        assertNull(taken(provider, "He wore a blue ", "shrt"))
        val predicted = runBlocking {
            provider.suggest(Subtype.DEFAULT, content("He wore a blue ", ""), provider.maxCandidates, true, true)
        }
        val offered = predicted.map { it.text.toString() }
        assertTrue("shirt" in offered, "offered after `blue`: $offered")
        assertEquals("shirt", taken(withPairs(host), "He wore a blue ", "shrt"))
    }

    @Test
    fun `a pair the user wrote twice lifts the reading it names after that word`() {
        val host = ShippedHost(prefs)
        val provider = withPairs(host)
        // `short` and `shirt` are both a letter away; neither leads far enough to be taken unasked.
        assertNull(taken(provider, "He wore a blue ", "shrt"))
        host.learned.notePair("blue", "shirt", "en")
        assertNull(taken(provider, "He wore a blue ", "shrt"), "one sighting is not enough")
        host.learned.notePair("blue", "Shirt", "en")
        assertEquals("shirt", taken(provider, "He wore a blue ", "shrt"), "two, in either case, are")
        // The corrector's own decision, by the spelling rule, now leads by more than the gate asks.
        val decision = provider.lastDecision
        assertEquals("shirt", decision?.lead)
        assertEquals(AutoCommitGate.Path.SPELLING, decision?.path)
        assertTrue(decision!!.confidence >= provider.tuning.minConfidence)
        assertNull(taken(provider, "He wore a red ", "shrt"), "only after the word it followed")
        // The other reading a letter away, when that is the pair the user wrote.
        host.learned.clear()
        repeat(2) { host.learned.notePair("blue", "short", "en") }
        assertEquals("short", taken(provider, "He wore a blue ", "shrt"))
    }

    @Test
    fun `a learned pair neither lifts nor hides a completion Space would take`() {
        val host = ShippedHost(prefs)
        val provider = withPairs(host)
        // `dinn` begins `dinner`, which leads, but not by enough to be taken unasked.
        assertNull(taken(provider, "We had a great ", "dinn"))
        val alone = provider.lastDecision
        assertEquals(AutoCommitGate.Path.COMPLETION, alone?.path)
        repeat(2) { host.learned.notePair("great", "dinner", "en") }
        assertNull(taken(provider, "We had a great ", "dinn"), "the pair lifts no completion Space would take")
        assertEquals(alone?.confidence, provider.lastDecision?.confidence)
        assertEquals("dinner", strip(provider, "We had a great ", "dinn").first().text.toString(), "the strip's may")
        // Nor does it hide one that is taken without it.
        assertEquals("weekend", taken(provider, "We had a great ", "weeke"))
        val weekend = provider.lastDecision
        repeat(2) { host.learned.notePair("great", "weekend", "en") }
        assertEquals("weekend", taken(provider, "We had a great ", "weeke"))
        assertEquals(AutoCommitGate.Path.COMPLETION, provider.lastDecision?.path)
        assertEquals(weekend?.confidence, provider.lastDecision?.confidence)
    }

    @Test
    fun `learned pairs count only while word learning is on, and while the tuning lets them`() {
        val host = ShippedHost(prefs)
        val provider = withPairs(host)
        repeat(2) { host.learned.notePair("blue", "shirt", "en") }
        assertEquals("shirt", taken(provider, "He wore a blue ", "shrt"))
        withLearningOff { assertNull(taken(provider, "He wore a blue ", "shrt")) }
        provider.tuning = provider.tuning.copy(learnedPairsInCorrection = false)
        assertNull(taken(provider, "He wore a blue ", "shrt"))
    }

    @Test
    fun `a key press reads the pairs the word before begins, never the whole store`() {
        val shipped = ShippedHost(prefs)
        var wholeStoreReads = 0
        val host = object : LatinLanguageProvider.Host by shipped {
            override suspend fun learnedPairs(lang: String): Map<String, Int> {
                wholeStoreReads++
                return shipped.learnedPairs(lang)
            }
        }
        val provider = withPairs(host)
        repeat(2) { shipped.learned.notePair("blue", "shirt", "en") }
        for (prefix in listOf("s", "sh", "shr", "shrt")) strip(provider, "He wore a blue ", prefix)
        assertEquals("shirt", taken(provider, "He wore a blue ", "shrt"))
        assertEquals(0, wholeStoreReads)
    }

    @Test
    fun `a word the user typed and kept before is not replaced because of a learned pair`() {
        val host = ShippedHost(prefs)
        val provider = withPairs(host)
        repeat(2) { host.learned.notePair("blue", "shirt", "en") }
        assertEquals("shirt", taken(provider, "He wore a blue ", "shrt"))
        host.learned.noteWord("shrt", "shrt", "en", 1)
        assertNull(taken(provider, "He wore a blue ", "shrt"))
    }

    /** A habit: every tap a little right of and below its key's centre. */
    private val habit = 0.15f to 0.3f

    /** [host]'s offsets taught the [habit], fifteen taps a key. */
    private fun learnHabit(host: ShippedHost, tuning: CorrectionReaders.Tuning) {
        val layout = EvalKeyboard.layout
        val keys = TapOffsets.keysOfLayout(layout)
        repeat(15) {
            for (ch in "qwertyuiopasdfghjklzxcvbnm") {
                val i = layout.indexOf(ch)
                val x = layout.centreX(i) + habit.first * keys.pitchX
                val y = layout.centreY(i) + habit.second * keys.pitchY
                host.learned.taps.learn(ch.toString(), floatArrayOf(x, y), layout, tuning)
            }
        }
    }

    /**
     * [word] typed with the [habit], but its letter at [slipAt] tapped [slip] key pitches from its key's centre: each
     * tap types the key whose centre is nearest, as nothing learned reads it. Returns what the trace holds.
     */
    private fun typeWithSlip(word: String, slipAt: Int, slip: Pair<Float, Float>): String {
        val layout = EvalKeyboard.layout
        val keys = TapOffsets.keysOfLayout(layout)
        TouchTrace.reset()
        return buildString {
            for ((k, ch) in word.withIndex()) {
                val i = layout.indexOf(ch)
                val (dx, dy) = if (k == slipAt) slip else habit
                val x = layout.centreX(i) + dx * keys.pitchX
                val y = layout.centreY(i) + dy * keys.pitchY
                val typed = (0 until layout.size)
                    .minBy { (layout.centreX(it) - x).let { d -> d * d } + (layout.centreY(it) - y).let { d -> d * d } }
                    .let { layout.codeAt(it).toChar() }
                TouchTrace.pendingTap(x, y)
                TouchTrace.commit(typed.toString())
                append(typed)
            }
        }
    }

    /** `water` typed with the [habit], but its `w` slipping down and left onto `a`: what the trace holds is `aater`. */
    private fun typeAater(): String = typeWithSlip("water", 0, -0.3f to 0.72f).also { check(it == "aater") }

    /** Slips that land on a neighbour past the key's edge, each: the word, which letter, and how far, in pitches. */
    private val slips = listOf(
        Triple("water", 0, -0.3f to 0.72f), // aater
        Triple("right", 0, -0.3f to 0.72f), // dight
        Triple("world", 2, -0.3f to 0.72f), // wodld
        Triple("years", 3, -0.3f to 0.72f), // yeads
        Triple("start", 4, -0.3f to 0.72f), // starf
        Triple("world", 2, 0.15f to 0.62f), // wofld
        Triple("while", 2, 0.45f to 0.62f), // whkle
        Triple("write", 2, 0.45f to 0.62f), // wrkte
        Triple("dream", 0, 0.45f to 0.62f), // xream
    )

    @Test
    fun `where this user's taps land moves how the decoder reads them`() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        // Fifteen taps a key: a low bar, so that the evaluation's small layout needs few taps to teach; and a cap that
        // leaves the habit whole, which is the example's.
        provider.tuning = provider.tuning.copy(tapOffsetMinTaps = 10, tapOffsetCap = 0.3)
        learnHabit(host, provider.tuning)
        for ((word, at, slip) in slips) {
            val typed = typeWithSlip(word, at, slip)
            assertEquals(word, taken(provider, "I think ", typed), "`$typed`: read where this user aims")
            provider.tuning = provider.tuning.copy(tapOffsetsApplied = false)
            typeWithSlip(word, at, slip)
            assertNull(taken(provider, "I think ", typed), "`$typed`: read at the key centres, left alone")
            provider.tuning = provider.tuning.copy(tapOffsetsApplied = true)
        }
        withLearningOff {
            assertNull(taken(provider, "I think ", typeAater()), "nothing learned is used with learning off")
        }
        assertEquals("water", taken(provider, "I think ", typeAater()))
        host.learned.clear()
        assertNull(taken(provider, "I think ", typeAater()), "forgotten")
    }

    @Test
    fun `offsets with too few taps behind them change nothing`() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        learnHabit(host, provider.tuning)
        // As shipped, a group moves its keys from a hundred taps' weight on: fifteen a key are not enough.
        assertNull(taken(provider, "I think ", typeAater()))
    }

    /** [word] typed with the [habit], each letter at its key's aim: what the trace holds. */
    private fun typeWithHabit(word: String): String {
        val layout = EvalKeyboard.layout
        val keys = TapOffsets.keysOfLayout(layout)
        TouchTrace.reset()
        for (ch in word) {
            val i = layout.indexOf(ch)
            val x = layout.centreX(i) + habit.first * keys.pitchX
            TouchTrace.pendingTap(x, layout.centreY(i) + habit.second * keys.pitchY)
            TouchTrace.commit(ch.toString())
        }
        return word
    }

    @Test
    fun `German typing reads nothing learned, as every language but English`() {
        val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        val fresh = LatinLanguageProvider(ShippedHost(prefs))
        val host = ShippedHost(prefs)
        val taught = withPairs(host).apply { tuning = tuning.copy(tapOffsetMinTaps = 10) }
        learnHabit(host, taught.tuning)
        for (lang in listOf("de", "en")) repeat(3) { host.learned.notePair("ich", "will", lang) }
        for ((prefix, word) in listOf(
            "Ich " to "wiel", "Das ist ein " to "Hasu", "Er " to "kommmt", "" to "Strasse", "Ich " to "weis",
            "Er sagte, " to "dsa", "Das ist " to "schon",
        )) {
            fun strip(provider: LatinLanguageProvider) = runBlocking {
                provider.suggest(german, content(prefix, typeWithHabit(word)), provider.maxCandidates, true, true)
            }.map { it.text.toString() to it.isEligibleForAutoCommit }
            assertEquals(strip(fresh), strip(taught), "$prefix[$word]")
        }
    }

    @Test
    fun `with nothing learned, the parts of this phase change nothing`() {
        val on = withPairs(ShippedHost(prefs))
        val off = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = tuning.copy(tapOffsetsApplied = false, learnedPairsInCorrection = false)
        }
        val inputs = listOf(
            "He wore a blue " to "shrt", "I think " to "aater", "So what " to "happend", "Let's grab " to "lunh",
            "We met at the " to "pakr", "Thanks for the " to "gfit", "" to "teh", "see you " to "soin",
        )
        for ((prefix, word) in inputs) {
            val typed = if (word == "aater") typeAater() else word.also { TouchTrace.reset() }
            val a = strip(on, prefix, typed).map { it.text.toString() to it.isEligibleForAutoCommit }
            if (word == "aater") typeAater()
            val b = strip(off, prefix, typed).map { it.text.toString() to it.isEligibleForAutoCommit }
            assertEquals(b, a, "$prefix[$word]")
        }
    }
}
