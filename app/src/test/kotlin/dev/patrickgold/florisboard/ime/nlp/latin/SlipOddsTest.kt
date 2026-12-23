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

import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a slip from one word to another costs ([SlipOdds]), by its kind and by where the finger landed. */
class SlipOddsTest {
    private val keys = SlipOdds.Keys(EvalKeyboard.layout)

    private class Listed(vararg listed: String) : SlipOdds.Words {
        private val words = listed.toSet()
        override val letters = ('a'..'z').toSet() + '\''
        override fun mayBeMeant(word: String) = word in words
        override fun contractionOf(letters: String) = Contractions.of(letters)?.takeIf { it in words }
    }

    private fun readings(typed: String, vararg listed: String, taps: FloatArray? = null, keys: SlipOdds.Keys? = this.keys) =
        SlipOdds.readings(typed, taps, keys, Listed(*listed)).associate { it.word to it.slip }

    /** Taps for [typed] on its keys, but those at [towards] the given share of the way to another key. */
    private fun taps(typed: String, vararg towards: Triple<Int, Char, Float>): FloatArray {
        val taps = EvalKeyboard.tapsFor(typed)
        for ((i, letter, share) in towards) {
            val (x, y) = EvalKeyboard.centres.getValue(letter)
            taps[2 * i] += (x - taps[2 * i]) * share
            taps[2 * i + 1] += (y - taps[2 * i + 1]) * share
        }
        return taps
    }

    @Test
    fun `every kind of slip costs what it is rarer by`() {
        fun cost(typed: String, meant: String) = readings(typed, meant)[meant]
        assertEquals(ln(0.0022), cost("form", "forum"), "a letter left out")
        assertEquals(ln(0.0022), cost("or", "for"), "the first one like any other")
        assertEquals(ln(0.0022), cost("care", "cared"), "and the last")
        assertEquals(ln(0.0005), cost("form", "from"), "two letters swapped")
        assertEquals(ln(0.0001), cost("latter", "later"), "a letter typed twice")
        assertEquals(ln(0.0002), cost("thew", "the"), "a letter brushed beside the last one")
        assertNull(cost("then", "the"), "an extra letter from nowhere near")
        assertEquals(ln(0.0002), cost("hot", "hat"), "a vowel for a vowel")
        assertEquals(ln(0.00395), cost("hone", "home")!!, 1e-9, "the key beside")
        assertEquals(ln(0.0007), cost("hone", "hoke")!!, 1e-9, "a key in the row above")
        assertNull(cost("hone", "hose"), "a key across the board")
        assertNull(cost("hone", "hint"), "two slips that no tap speaks for")
        assertNull(cost("the", "the"), "itself")
    }

    @Test
    fun `without a keyboard to measure on, only the slips that need none are read`() {
        val read = readings("hone", "home", "phone", "hoen", "hine", keys = null)
        assertEquals(setOf("phone", "hoen", "hine"), read.keys)
    }

    @Test
    fun `of two ways to the same word the likelier counts`() {
        // `i` for `u` is both a vowel for a vowel and the key beside.
        assertEquals(ln(0.00395), readings("bit", "but").getValue("but"), 1e-9)
        val picked = taps("bit").also { it[2] = Float.NaN; it[3] = Float.NaN }
        assertEquals(ln(0.0002), readings("bit", "but", taps = picked).getValue("but"), 1e-9, "no missed key")
    }

    @Test
    fun `where the finger landed decides between two keys`() {
        fun odds(share: Float) = readings("hone", "home", taps = taps("hone", Triple(2, 'm', share))).getValue("home")
        assertEquals(0.0, odds(0.5f), 0.01, "on the border")
        assertTrue(odds(0f) < -6.0, "hit squarely")
        assertTrue(odds(0.25f) in -4.5..-3.5)
        assertTrue(odds(0.45f) > odds(0.35f))
        // Without the tap it could be either.
        assertTrue(readings("hone", "home").getValue("home") in odds(0f)..odds(0.5f))
    }

    @Test
    fun `the border lies where this user's taps say`() {
        // A thumb that lands a fifth of a key to the left: a tap a third of the way from n to m was aimed at m.
        val (xs, ys) = EvalKeyboard.layout.let { l -> List(l.size) { l.centreX(it) } to List(l.size) { l.centreY(it) } }
        val aimed = SlipOdds.Keys(EvalKeyboard.layout.aimedAt(xs.map { it - 0.2f }.toFloatArray(), ys.toFloatArray()))
        val taps = taps("hone", Triple(2, 'm', 0.3f))
        assertEquals(0.0, readings("hone", "home", taps = taps, keys = aimed).getValue("home"), 0.05)
        assertTrue(readings("hone", "home", taps = taps).getValue("home") < -2.5)
    }

    @Test
    fun `distances are measured from key to key, whatever the layout's unit`() {
        // The app's unit is the visible key, a tenth less than the way from one key to the next.
        val scaled = EvalKeyboard.layout.let { l ->
            KeyProximityInfo.Layout(
                IntArray(l.size) { l.codeAt(it) },
                FloatArray(l.size) { l.centreX(it) * 1.1f }, FloatArray(l.size) { l.centreY(it) * 1.1f },
            )
        }
        val taps = taps("hone", Triple(2, 'm', 0.4f))
        assertEquals(
            readings("hone", "home", taps = taps).getValue("home"),
            readings("hone", "home", taps = taps.map { it * 1.1f }.toFloatArray(), keys = SlipOdds.Keys(scaled)).getValue("home"),
            0.01,
        )
    }

    @Test
    fun `a letter picked from a popup was meant`() {
        val taps = taps("hone").also { it[4] = Float.NaN; it[5] = Float.NaN }
        assertEquals(setOf("phone"), readings("hone", "home", "phone", taps = taps).keys)
    }

    @Test
    fun `several missed keys are read where every tap leaves its key in doubt`() {
        val toY = Triple(0, 'y', 0.45f)
        val toU = Triple(2, 'u', 0.45f)
        val both = readings("toy", "you", taps = taps("toy", toY, toU))["you"]
        assertNotNull(both)
        assertEquals(
            SlipOdds.tapOdds(4.45f, 0f, 't', 'y', keys) + SlipOdds.tapOdds(5.45f, 0f, 'y', 'u', keys), both, 1e-3,
            "each at its own odds",
        )
        assertNull(readings("toy", "you", taps = taps("toy", toY))["you"], "one of the keys hit squarely")
        assertNull(readings("toy", "you")["you"], "no taps to ask")
        // Three, and no more.
        fun missed(typed: String, meant: String) = readings(
            typed, meant, taps = taps(typed, *typed.indices.map { Triple(it, meant[it], 0.5f) }.toTypedArray()),
        )[meant]
        assertNotNull(missed("yjr", "the"))
        assertNull(missed("yjrm", "then"))
    }

    @Test
    fun `only slips likelier than asked for are looked for`() {
        val listed = arrayOf("home", "phone", "hoen", "hine", "hoke", "one")
        val taps = taps("hone", Triple(2, 'm', 0.4f))
        val all = readings("hone", *listed, taps = taps)
        for (over in listOf(-9.0, -7.0, -6.0, -2.0)) {
            val some = SlipOdds.readings("hone", taps, keys, Listed(*listed), over).associate { it.word to it.slip }
            assertEquals(all.filterValues { it > over }, some, "over $over")
        }
    }

    @Test
    fun `a contraction is looked for only near its letters`() {
        for (typed in listOf("dknt", "didn", "dotn", "cabt", "wouldmt", "donnt", "dont")) {
            assertTrue(Contractions.isNear(typed), typed)
        }
        for (typed in listOf("keyb", "recei", "tomorr", "keybo", "wouldmtt")) {
            assertFalse(Contractions.isNear(typed), typed)
        }
    }

    @Test
    fun `British and American spellings are no slips of each other`() {
        assertEquals(emptySet(), readings("realise", "realize").keys)
        assertEquals(emptySet(), readings("organizing", "organising").keys)
        assertEquals(setOf("so"), readings("zo", "so").keys, "a first letter is no spelling")
        assertEquals(setOf("fizz"), readings("fisz", "fizz").keys, "nor one before a consonant")
    }

    @Test
    fun `an apostrophe is left out of contractions alone`() {
        assertEquals(mapOf("i'd" to ln(0.26 / 0.74)), readings("id", "i'd"))
        assertEquals(emptyMap(), readings("dogs", "dog's"))
        assertEquals(emptyMap(), readings("dont", "do"), "nor of one the list lacks")
    }

    @Test
    fun `a slip in a contraction without its apostrophe is a slip on top of it`() {
        val left = ln(0.26 / 0.74)
        assertEquals(ln(0.0022) + left, readings("didn", "didn't").getValue("didn't"), 1e-9, "the last letter")
        assertEquals(ln(0.0005) + left, readings("dotn", "don't").getValue("don't"), 1e-9, "two swapped")
        // Where the letters are a word as well, both are read.
        val read = readings("welk", "well", "we'll", taps = taps("welk", Triple(3, 'l', 0.45f)))
        assertEquals(read.getValue("well") + left, read.getValue("we'll"), 1e-9, "the key beside, by its tap")
    }

    @Test
    fun `chat spellings and swear words are neither changed nor put in`() {
        for (word in listOf("ur", "thx", "shit", "sex", "ass", "crap")) assertTrue(SlipOdds.isLeftAlone(word), word)
        for (word in listOf("shut", "sec", "duck", "as", "the")) assertFalse(SlipOdds.isLeftAlone(word), word)
    }
}
