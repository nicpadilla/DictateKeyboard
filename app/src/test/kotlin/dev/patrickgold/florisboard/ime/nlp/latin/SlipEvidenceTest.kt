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

import dev.patrickgold.florisboard.ime.text.key.KeyType
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.lib.FlorisRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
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
    fun `the first letter is one like any other`() {
        assertEquals(Slips(swapped = 1), hitWell("hte", "the"))
        assertEquals(Slips(leftOut = 1), hitWell("ithout", "without"))
        assertEquals(Slips(farOff = 1), hitWell("mhe", "the"))
        assertEquals(Slips(typedTwice = 1), hitWell("aapple", "apple"))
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
        assertEquals(Double.POSITIVE_INFINITY, SlipEvidence(typed, picked, EvalKeyboard.layout, ::keySq).costOf("haen"))
        assertEquals(Slips(leftOut = 1), slips(typed, "hangen", picked), "what stands beside it may still be a slip")
        assertEquals(1, slips(typed, "hagem", picked)?.misHit)
        assertEquals(Slips(leftOut = 1, stray = 1), slips(typed, "hgaen", picked), "no swap, which would move it too")
    }

    @Test
    fun `asking only for the cost gives the same answer as counting slips`() {
        for ((typed, words) in listOf(
            "bankrupy" to listOf("bankrupt", "bankruptcy", "bank", "bankrupy"),
            "calery" to listOf("gallery", "celery", "caller"),
            "probl" to listOf("problem", "probably", "pro"),
            "wierd" to listOf("weird", "wired", "wider"),
        )) {
            val evidence = SlipEvidence(typed, null, null, ::keySq)
            for (word in words) assertEquals(assertNotNull(evidence.of(word)).cost, evidence.costOf(word), word)
        }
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

    /** The letters in keys [width] by [height] dp, [shown] dp of the width visible, set out as in [EvalKeyboard]. */
    private fun keysOf(width: Float, height: Float, shown: Float = width * 0.9f): KeyProximityInfo.Layout {
        val centres = EvalKeyboard.centres.entries.toList()
        return KeyProximityInfo.Layout(
            IntArray(centres.size) { centres[it].key.code },
            FloatArray(centres.size) { centres[it].value.first * width / shown },
            FloatArray(centres.size) { centres[it].value.second / EvalKeyboard.ROW_HEIGHT * height / shown },
            unitDp = shown,
        )
    }

    /** [typed] on [keys] as a slip of [meant], one letter off, whose tap fell [down] of the way to the key meant. */
    private fun read(typed: String, meant: String, keys: KeyProximityInfo.Layout, down: Float = 0f): Slips {
        val at = typed.indices.first { typed[it] != meant[it] }
        val taps = FloatArray(2 * typed.length) { i ->
            val centre = if (i % 2 == 0) keys::centreX else keys::centreY
            val hit = centre(keys.indexOf(typed[i / 2]))
            if (i / 2 == at) hit + down * (centre(keys.indexOf(meant[at])) - hit) else hit
        }
        return SlipEvidence(typed, taps, keys, keys::sqDistanceBetween).of(meant)!!
    }

    @Test
    fun `held sideways, the same keys are neighbours, and a tap in the middle of one says that it was meant`() {
        val upright = keysOf(39.1f, 56.9f)
        val shown = keysOf(89f, 48f, shown = 85f)
        val sideways = shown.heldUpright
        fun near(keys: KeyProximityInfo.Layout, a: Char, b: Char) =
            keys.sqDistanceBetween(a, b)!! <= CorrectionReaders.NEAR_KEY_SQ
        for (a in 'a'..'z') for (b in 'a'..'z') assertEquals(near(upright, a, b), near(sideways, a, b), "$a and $b")
        assertTrue(near(shown, 'q', 'z'), "as wide as they are, two rows apart is near")

        assertTrue(read("hot", "bot", sideways).tapCost > 2 * read("hot", "bot", shown).tapCost, "squarely on the `h`")
        assertTrue(read("hot", "bot", sideways, down = 0.45f).tapCost < 0.5, "between the two")
    }

    @Test
    fun `every phone held upright is measured as it is, with low keys too`() {
        // Screens of 360, 412 and 448 dp, the keyboard as high as it comes and made lower.
        for (width in listOf(36f, 41.2f, 44.8f)) for (height in listOf(56.9f, 45.5f, 35f)) {
            val keys = keysOf(width, height)
            assertSame(keys, keys.heldUpright, "$width by $height dp")
        }
        assertSame(EvalKeyboard.layout, EvalKeyboard.layout.heldUpright, "nor one whose size is not known")
        // A phone held sideways, and a small tablet held upright.
        for ((width, height) in listOf(83.5f to 42.9f, 60f to 72f)) {
            val keys = keysOf(width, height)
            assertTrue(keys.heldUpright.timesUpright > 1.5f, "$width by $height dp")
            assertEquals(keys.timesUpright, keys.heldUpright.timesUpright, "asked again it is measured the same")
        }
    }

    @Test
    fun `the keyboard on the screen says how large its keys are`() {
        val keys = "gh".mapIndexed { i, letter ->
            TextKey(TextKeyData(type = KeyType.CHARACTER, code = letter.code, label = letter.toString())).also {
                it.visibleBounds.applyFrom(FlorisRect.new(i * 267f, 0f, i * 267f + 255f, 140f))
            }
        }
        try {
            KeyProximityInfo.update(keys, density = 3f)
            assertEquals(85f, KeyProximityInfo.snapshot()!!.unitDp)
            assertEquals(89 / 39.1f, KeyProximityInfo.snapshot()!!.timesUpright, 0.01f)
            KeyProximityInfo.update(keys)
            assertEquals(1f, KeyProximityInfo.snapshot()!!.timesUpright, "no density, no size")
        } finally {
            KeyProximityInfo.reset()
        }
    }
}
