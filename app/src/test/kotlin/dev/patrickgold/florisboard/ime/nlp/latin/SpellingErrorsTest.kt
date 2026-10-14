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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The spelling-error model on its own (keyboards project, phase 5); `CorrectionReadersTest` checks the decision it
 * feeds, and `DevSetReplayTest` measures what it is worth.
 */
class SpellingErrorsTest {

    private val tuning = CorrectionReaders.Tuning(soundAlikeBonus = 0.0)

    private fun keySq(a: Char, b: Char): Float? {
        val (ax, ay) = EvalKeyboard.centres[a] ?: return null
        val (bx, by) = EvalKeyboard.centres[b] ?: return null
        return (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
    }

    private fun cost(typed: String, cand: String, points: FloatArray? = null, with: CorrectionReaders.Tuning = tuning) =
        SpellingErrors(typed, points, EvalKeyboard.layout.takeIf { points != null }, ::keySq, with).cost(cand)

    /** A tap at the centre of each key of [typed]. */
    private fun centres(typed: String) = FloatArray(2 * typed.length) { i ->
        EvalKeyboard.centres.getValue(typed[i / 2]).let { if (i % 2 == 0) it.first else it.second }
    }

    @Test
    fun `one edit costs what the one-edit readings charge for its kind`() {
        assertEquals(tuning.slipCost, cost("becuase", "because"), 1e-9, "two letters the wrong way round")
        assertEquals(tuning.doubledLetterCost, cost("changee", "change"), 1e-9, "a key pressed twice")
        assertEquals(tuning.doubledLetterCost, cost("comitee", "commitee"), 1e-9, "one of a pair typed once")
        assertEquals(tuning.slipCost, cost("definately", "definitely"), 1e-9, "a vowel for another")
        assertEquals(tuning.slipCost, cost("drea", "dream"), 1e-9, "a letter left out")
        assertEquals(tuning.otherEditCost, cost("extentions", "extensions"), 1e-9, "a key far away")
    }

    @Test
    fun `the second edit costs more than its kind`() {
        assertEquals(2 * tuning.slipCost + tuning.secondEditCost, cost("becuaes", "because"), 1e-9)
        assertEquals(2 * tuning.doubledLetterCost + tuning.secondEditCost, cost("comitee", "committee"), 1e-9)
    }

    @Test
    fun `a tap near the edge of the meant key makes a letter read as it cheap`() {
        // `because` with its u and a swapped, and the last tap on the r just beside the e.
        val typed = "becuasr"
        val atCentres = centres(typed)
        val nearTheE = atCentres.copyOf().apply { this[2 * 6] = 2.55f }
        val far = cost(typed, "because", atCentres)
        val near = cost(typed, "because", nearTheE)
        assertEquals(2 * tuning.slipCost + tuning.secondEditCost, far, 1e-9, "at the r's centre, a near key")
        assertTrue(near < far - 2.0, "near the e: $near against $far")
        // A deliberately chosen character carries no tap, and is read as a near key at most.
        val chosen = nearTheE.copyOf().apply { this[2 * 6] = Float.NaN; this[2 * 6 + 1] = Float.NaN }
        assertEquals(far, cost(typed, "because", chosen), 1e-9)
    }

    @Test
    fun `whether a word sounds like the typed one is asked apart from its cost`() {
        val errors = SpellingErrors("fonetic", null, null, ::keySq, CorrectionReaders.Tuning())
        assertTrue(errors.soundsAlike("phonetic"))
        assertFalse(errors.soundsAlike("frenetic"))
        // The decision takes the discount off, and only for a word that could lead (`CorrectionReadersTest`).
        assertEquals(cost("fonetic", "phonetic"), errors.cost("phonetic"), 1e-9)
    }
}
