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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which slips lie between a typed word and a meant one, and what the taps say about them. */
class SlipEvidenceTest {

    private fun keySq(a: Char, b: Char): Float? {
        val (ax, ay) = EvalKeyboard.centres[a] ?: return null
        val (bx, by) = EvalKeyboard.centres[b] ?: return null
        return (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
    }

    /** A tap at the centre of each key of [typed]. */
    private fun centres(typed: String) = FloatArray(2 * typed.length) { i ->
        EvalKeyboard.centres.getValue(typed[i / 2]).let { if (i % 2 == 0) it.first else it.second }
    }

    /** The slips alone, without the price that only chooses what is weighed. */
    private fun slips(typed: String, meant: String, points: FloatArray? = null): Slips? =
        SlipEvidence(typed, points, EvalKeyboard.layout.takeIf { points != null }, ::keySq).of(meant)?.copy(cost = 0.0)

    /** As [slips], for what the letters alone say: every tap at the centre of its key. */
    private fun hitWell(typed: String, meant: String): Slips? = slips(typed, meant, centres(typed))

    @Test
    fun `each kind of slip is told from the others`() {
        assertEquals(Slips(swapped = 1), hitWell("becuase", "because"), "two neighbours swapped are one slip")
        assertEquals(Slips(typedTwice = 1), hitWell("changee", "change"))
        assertEquals(Slips(leftSingle = 1), hitWell("comitee", "commitee"))
        assertEquals(Slips(leftOut = 1), hitWell("drea", "dream"))
        assertEquals(Slips(misspelt = 1), hitWell("definately", "definitely"), "a vowel for a vowel")
        assertEquals(Slips(farOff = 1), hitWell("extentions", "extensions"))
        assertEquals(Slips(strayBeside = 1), hitWell("thjis", "this"), "a neighbour of the h pressed with it")
        assertEquals(Slips(stray = 1), hitWell("thwis", "this"))
        assertEquals(Slips(unmarked = 1), hitWell("theyve", "they've"))
        assertEquals(Slips(), hitWell("same", "same"))
    }

    @Test
    fun `the first letter is told apart, whatever happened to it`() {
        assertEquals(Slips(swapped = 1, atStart = true), hitWell("hte", "the"))
        assertEquals(Slips(leftOut = 1, atStart = true), hitWell("ithout", "without"))
        assertEquals(Slips(farOff = 1, atStart = true), hitWell("mhe", "the"))
        assertEquals(false, hitWell("teh", "the")?.atStart, "the second and third are no first letter")
        assertEquals(false, hitWell("aapple", "apple")?.atStart, "nor is the second of two, the first one was right")
    }

    @Test
    fun `several slips are counted one by one`() {
        assertEquals(Slips(leftSingle = 2), hitWell("comitee", "committee"))
        assertEquals(Slips(swapped = 1, leftOut = 1), hitWell("becuas", "because"))
        assertEquals(2, hitWell("becuas", "because")?.edits)
        assertEquals(Slips(leftOut = 3), hitWell("prob", "problem"))
    }

    @Test
    fun `the tap decides between a missed key and a misspelling`() {
        val typed = "grammat"
        val near = centres(typed).apply { this[2 * 6] = 3.45f }
        val missed = assertNotNull(slips(typed, "grammar", near))
        assertEquals(1, missed.misHit)
        assertEquals(0, missed.misspelt)
        assertTrue(missed.tapCost < 1.0, "hardly nearer to the t than to the r: ${missed.tapCost}")

        // One key over and hit in the middle: 1 key width squared, 2.5 nats, still a finger that missed.
        val onTheNeighbour = assertNotNull(hitWell(typed, "grammar"))
        assertEquals(1, onTheNeighbour.misHit)
        assertEquals(2.5, onTheNeighbour.tapCost, 1e-5)

        // Two keys over, no finger misses that far: a neighbour typed for it, or anything at all.
        assertEquals(Slips(misspelt = 1), hitWell("grammay", "grammar"))
        assertEquals(Slips(farOff = 1), hitWell("grammak", "grammar"))
    }

    @Test
    fun `without taps the distance of the keys stands in`() {
        assertEquals(Slips(misHit = 1, tapCost = 2.5), slips("grammat", "grammar"))
        assertEquals(Slips(misspelt = 1), slips("definately", "definitely"))
        assertEquals(Slips(farOff = 1), slips("extentions", "extensions"))
        assertFalse(slips("grammat", "grammar")!!.tapsAgree, "nothing was tapped, so no tap agrees")
    }

    @Test
    fun `taps that lie close to the meant keys agree with them`() {
        val close = centres("wprk").apply { this[2 * 1] = 8.45f }
        assertTrue(slips("wprk", "work", close)!!.tapsAgree)
        assertFalse(hitWell("wprk", "work")!!.tapsAgree, "a whole key off")
        val short = slips("wpk", "work", centres("wpk").apply { this[2 * 1] = 8.45f })!!
        assertFalse(short.tapsAgree, "a letter is missing too")
    }

    @Test
    fun `a letter picked from the popup is never taken for a slip`() {
        val typed = "hagen"
        val picked = centres(typed).apply { this[2 * 2] = Float.NaN; this[2 * 2 + 1] = Float.NaN }
        assertNull(slips(typed, "haven", picked), "read as another letter")
        assertNull(slips(typed, "haen", picked), "dropped")
        assertEquals(Slips(leftOut = 1), slips(typed, "hangen", picked), "what stands beside it may still be a slip")
        assertEquals(1, slips(typed, "hagem", picked)?.misHit)
        assertEquals(Slips(leftOut = 1, stray = 1), slips(typed, "hgaen", picked), "no swap, which would move it too")
    }

    @Test
    fun `an accent left out counts as an apostrophe does`() {
        assertEquals(Slips(unmarked = 1), hitWell("munoz", "muñoz"))
        assertEquals(Slips(unmarked = 2), hitWell("rene", "réné"))
        assertEquals(Slips(unmarked = 1, leftOut = 1), hitWell("munz", "muñoz"))
    }

    @Test
    fun `a word cut short is priced as one and not by its missing letters`() {
        fun cost(typed: String, meant: String) = SlipEvidence(typed, null, null, ::keySq).of(meant)!!.cost
        assertTrue(cost("problm", "problem") > cost("proble", "problem"))
        assertTrue(cost("probl", "problem") < 2 * cost("problm", "problem"))
    }

    @Test
    fun `one evidence serves words of any length`() {
        val evidence = SlipEvidence("wierd", null, null, ::keySq)
        assertEquals(1, evidence.of("weird")!!.swapped)
        assertEquals(6, evidence.of("wierdnesses")!!.edits)
        assertEquals(1, evidence.of("weird")!!.swapped, "nothing of the longer word is left in the tables")
        assertEquals(5, evidence.of("")!!.edits)
    }
}
