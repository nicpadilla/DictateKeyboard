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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What must hold for the weights whatever `tools/autocorrect` fits them to: evidence for a reading raises the
 * confidence, evidence for the word as typed lowers it.
 */
class CorrectionOddsTest {

    private val letters = LetterModel(listOf("because", "keyboard", "interesting", "their"))

    /** How sure [reading] is for [typed], against the word as typed and [others]. */
    private fun confidence(reading: Reading, typed: UnlistedWord, others: List<Reading> = emptyList()) =
        CorrectionOdds.confidence(
            CorrectionOdds.reading(reading),
            others.map { CorrectionOdds.reading(it) } + CorrectionOdds.asTyped(typed, letters),
        )

    private fun typed(
        length: Int = 7,
        rare: Boolean = false,
        context: Boolean = true,
        unknown: Double = 0.0,
        before: Boolean = false,
        halfKnown: Boolean = false,
    ) = "becuaseinterestingkeyboard".take(length).let {
        UnlistedWord(
            it, it, isRareForm = rare, isHalfKnown = halfKnown, hasContext = context, unknownBefore = unknown,
            isWrittenBefore = before,
        )
    }

    private fun reading(freq: Int = 220, chance: Double = -8.0, slips: Slips = Slips(swapped = 1)) =
        Reading("because", freq, slips).apply { weighFor(typed(), Rules(), chance) }

    @Test
    fun `a more frequent, more expected or closer word is never less likely`() {
        for (hasContext in listOf(true, false)) {
            val typed = typed(context = hasContext)
            val base = confidence(reading(), typed)
            assertTrue(confidence(reading(freq = 240), typed) > base)
            assertTrue(confidence(reading(chance = -6.0), typed) > base)
            val near = confidence(reading(slips = Slips(misHit = 1, tapCost = 0.5)), typed)
            val far = confidence(reading(slips = Slips(misHit = 1, tapCost = 2.0)), typed)
            assertTrue(near > far)
            assertTrue(far > confidence(reading(slips = Slips(farOff = 1)), typed), "any tap beats a key far away")
        }
    }

    @Test
    fun `one more slip is never good news, however long the word`() {
        for (length in 3..20) {
            val typed = typed(length)
            for (kind in listOf<(Int) -> Slips>(
                { Slips(misHit = it, tapCost = 0.1 * it) }, { Slips(misspelt = it) }, { Slips(leftOut = it) },
                { Slips(swapped = it) }, { Slips(typedTwice = it) }, { Slips(stray = it) }, { Slips(leftSingle = it) },
                { Slips(misHit = 1, leftOut = it - 1) },
            )) {
                val confidences = (1..4).map { confidence(reading(slips = kind(it)), typed) }
                assertTrue(
                    confidences.zipWithNext().all { (fewer, more) -> more < fewer },
                    "$length letters, ${kind(1)}: $confidences",
                )
            }
        }
    }

    @Test
    fun `a second word just as good halves the chance`() {
        val typed = typed()
        val strong = reading(freq = 250, chance = -3.0)
        val alone = confidence(strong, typed)
        val rivalled = confidence(strong, typed, listOf(reading(freq = 250, chance = -3.0)))
        assertTrue(alone > 0.0)
        assertTrue(rivalled < 0.0, "two equal readings and the typed word: none has more than half")
        assertTrue(confidence(strong, typed, listOf(reading(freq = 160))) < alone)
    }

    @Test
    fun `what speaks for the word as typed lowers every confidence`() {
        val base = confidence(reading(), typed())
        assertTrue(confidence(reading(), typed(unknown = 1.0 / 3)) < base, "a word nobody knows before it")
        assertTrue(confidence(reading(), typed(unknown = 1.0)) < confidence(reading(), typed(unknown = 1.0 / 3)))
        assertTrue(confidence(reading(), typed(before = true)) < base, "it stands in the text already")
        assertTrue(confidence(reading(), typed(rare = true)) < base, "Hunspell knows it")
        assertTrue(confidence(reading(), typed(halfKnown = true)) < base, "some people write it")
        val short = confidence(reading(), typed(5)) - confidence(reading(), typed(5, rare = true))
        val long = confidence(reading(), typed(9)) - confidence(reading(), typed(9, rare = true))
        assertTrue(long > short, "the more so the longer it is")
    }

    @Test
    fun `letters that never follow each other are no name`() {
        val name = UnlistedWord("interea", "interea")
        val slip = UnlistedWord("tzxqkwv", "tzxqkwv")
        assertTrue(CorrectionOdds.asTyped(name, letters) > CorrectionOdds.asTyped(slip, letters))
    }

    @Test
    fun `the strengths are far enough apart to be told from each other`() {
        val (cautious, balanced, aggressive) = AutoCorrectStrength.entries.map(CorrectionOdds::bar)
        assertTrue(cautious >= balanced + 0.5 && balanced >= aggressive + 0.5, "$cautious, $balanced, $aggressive")
    }

    @Test
    fun `the confidence is the chance's logarithm against everything else together`() {
        assertEquals(1.5, CorrectionOdds.confidence(2.5, listOf(1.0)), 1e-9)
        assertEquals(1.5 - kotlin.math.ln(2.0), CorrectionOdds.confidence(2.5, listOf(1.0, 1.0)), 1e-9)
        assertEquals(1.5, CorrectionOdds.confidence(2.5, listOf(1.0, -5000.0)), 1e-9, "no number is too small")
        assertEquals(Double.POSITIVE_INFINITY, CorrectionOdds.confidence(2.5, emptyList()))
    }
}
