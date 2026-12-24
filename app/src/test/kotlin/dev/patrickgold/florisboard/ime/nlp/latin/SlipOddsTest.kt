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
    /**
     * The letters of a keyboard whose keys lie [pitch] apart across and [row] down, in visible key widths, each of them
     * [dp] wide: a phone held upright, unless told.
     */
    private class Board(pitch: Float = 39.1f / 35.1f, row: Float = 56.9f / 35.1f, dp: Float = 35.1f) {
        private val centres = EvalKeyboard.centres
            .mapValues { (_, at) -> at.first * pitch to at.second / EvalKeyboard.ROW_HEIGHT * row }

        val layout = KeyProximityInfo.Layout(
            centres.keys.map { it.code }.toIntArray(),
            centres.values.map { it.first }.toFloatArray(), centres.values.map { it.second }.toFloatArray(), unitDp = dp,
        )
        val keys = SlipOdds.Keys(layout)

        /** Taps for [typed] on its keys, but those at [towards] the given share of the way to another key. */
        fun taps(typed: String, vararg towards: Triple<Int, Char, Float>): FloatArray {
            val taps = typed.flatMap { centres.getValue(it).toList() }.toFloatArray()
            for ((i, letter, share) in towards) {
                val (x, y) = centres.getValue(letter)
                taps[2 * i] += (x - taps[2 * i]) * share
                taps[2 * i + 1] += (y - taps[2 * i + 1]) * share
            }
            return taps
        }
    }

    private val phone = Board()
    private val keys = phone.keys

    private class Listed(vararg listed: String) : SlipOdds.Words {
        private val words = listed.toSet()
        override val letters = ('a'..'z').toSet() + '\''
        override fun mayBeMeant(word: String) = word in words
        override fun contractionOf(letters: String) = Contractions.of(letters)?.takeIf { it in words }
    }

    private fun readings(typed: String, vararg listed: String, taps: FloatArray? = null, keys: SlipOdds.Keys? = this.keys) =
        SlipOdds.readings(typed, taps, keys, Listed(*listed)).associate { it.word to it.slip }

    private fun taps(typed: String, vararg towards: Triple<Int, Char, Float>) = phone.taps(typed, *towards)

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
    fun `distances are measured from key to key, whatever the layout's unit`() {
        // The app's unit is the visible key, a tenth less than the way from one key to the next.
        val scaled = Board(1f, 1.455f)
        fun odds(on: Board) =
            readings("hone", "home", taps = on.taps("hone", Triple(2, 'm', 0.4f)), keys = on.keys).getValue("home")
        assertEquals(odds(phone), odds(scaled), 0.01)
    }

    @Test
    fun `held sideways, a key hit in its middle is no more in doubt`() {
        // Keys of 89 by 48 dp, 85 of them visible.
        val sideways = Board(89f / 85, 48f / 85, dp = 85f)
        for ((typed, meant) in listOf("hot" to "bot", "kind" to "mind", "size" to "sixe", "fan" to "can", "gate" to "bate")) {
            fun odds(share: Float): Double {
                val at = typed.indices.first { typed[it] != meant[it] }
                val taps = sideways.taps(typed, Triple(at, meant[at], share))
                return readings(typed, meant, taps = taps, keys = sideways.keys).getValue(meant)
            }
            assertTrue(odds(0f) < -7.0, "$typed > $meant: ${odds(0f)}")
            assertEquals(0.0, odds(0.5f), 0.01, "on the border")
        }
        // Beside it as well: a finger is no wider there.
        fun beside(on: Board) =
            readings("hone", "home", taps = on.taps("hone", Triple(2, 'm', 0.3f)), keys = on.keys).getValue("home")
        assertTrue(beside(sideways) < beside(phone) - 1.5, "${beside(sideways)} sideways, ${beside(phone)} upright")
        // And the same keys are neighbours, two rows apart is none.
        for (letter in 'a'..'z') assertEquals(keys.near(letter).toSet(), sideways.keys.near(letter).toSet(), "$letter")
        assertEquals(ln(0.0007), readings("hone", "hoke", keys = sideways.keys).getValue("hoke"), 1e-9, "another row")
    }

    @Test
    fun `a single letter takes a tap in doubt, or more from the words around it`() {
        assertEquals(emptySet(), readings("f", "d").keys, "no tap to ask")
        assertEquals(emptySet(), readings("f", "d", taps = taps("f")).keys, "hit squarely")
        assertEquals(setOf("d"), readings("f", "d", taps = taps("f", Triple(0, 'd', 0.4f))).keys)
        assertEquals(ln(0.0022) - 2, readings("f", "of").getValue("of"), 1e-9)
        assertEquals(ln(0.0022), readings("ff", "off").getValue("off"), 1e-9)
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
        val at = taps("toy", toY, toU)
        assertEquals(
            SlipOdds.tapOdds(at[0], at[1], 't', 'y', keys) + SlipOdds.tapOdds(at[4], at[5], 'y', 'u', keys), both, 1e-3,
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
    fun `whatever one slip makes of a contraction is near one`() {
        for (letters in listOf("dont", "youre", "im", "wouldnt", "its")) {
            for (i in letters.indices) {
                val (head, letter, tail) = Triple(letters.take(i), letters[i], letters.drop(i + 1))
                val slips = listOf(head + tail, "$head$letter$letter$tail", "${head}x$tail", "${head}x$letter$tail") +
                    listOfNotNull(tail.firstOrNull()?.let { "$head$it$letter${tail.drop(1)}" })
                for (typed in slips) assertTrue(Contractions.isNear(typed), "$typed for $letters")
            }
        }
        assertFalse(Contractions.isNear("keyboard"))
    }

    @Test
    fun `two letters are as far apart as their keys`() {
        val layout = EvalKeyboard.layout
        for (a in 'a'..'z') for (b in 'a'..'z') {
            val between = layout.sqDistanceBetween(layout.indexOf(a), layout.indexOf(b))
            assertEquals(between, layout.sqDistanceBetween(a, b), "$a to $b")
            assertEquals(between, layout.sqDistanceBetween(a.uppercaseChar(), b), "whatever their case")
        }
        assertNull(layout.sqDistanceBetween('a', '\''), "it has no key")
    }

    @Test
    fun `chat spellings and swear words are not changed, nor put in but for the longer spellings`() {
        for (word in listOf("ur", "thx", "lol", "shit", "sex", "ass")) assertTrue(SlipOdds.isLeftAlone(word), word)
        for (word in listOf("shut", "sec", "duck", "as", "the")) assertFalse(SlipOdds.isLeftAlone(word), word)
        for (word in listOf("ur", "np", "r", "shit", "sex", "hoe")) assertTrue(SlipOdds.isNeverPutIn(word), word)
        for (word in listOf("lol", "omg", "nah", "btw", "the")) assertFalse(SlipOdds.isNeverPutIn(word), word)
    }
}
