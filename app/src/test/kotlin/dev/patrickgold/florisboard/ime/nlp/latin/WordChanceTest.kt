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

import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [WordChance] on the shipped tables, against the figures of the offline script its limits were chosen with. */
class WordChanceTest {
    private val context = PackedTables { path -> ShippedHost.assetFile(path).inputStream() }.context!!

    private fun chanceOf(places: Map<String, Int>) =
        WordChance({ places[it] ?: -1 }, context.pairs, context.triples, context.totals)

    @Test
    fun `the figures of the offline script`() {
        // The places these words had in the list then. The list itself may gain and lose words, and the figures with
        // it.
        val chance = chanceOf(
            mapOf(
                "the" to 0, "you" to 2, "of" to 6, "be" to 20, "my" to 24, "from" to 38, "here" to 50, "it's" to 58,
                "home" to 162, "form" to 718, "sunday" to 1521, "hone" to 17226, "od" to 22967, "tou" to 38040,
                "thr" to 46331,
            ),
        )
        val expected = listOf(
            // Nothing before, and a word the list lacks.
            Triple("the", listOf(), -3.366028973),
            Triple("thr", listOf(), -13.461814525),
            Triple("zzyzx", listOf(), -16.0),
            // A pair and no triple, neither, a triple.
            Triple("the", listOf("i", "just"), -6.156304391),
            Triple("thr", listOf("i", "just"), -14.840662835),
            Triple("home", listOf("just", "got"), -5.462036650),
            Triple("hone", listOf("just", "got"), -13.720848834),
            Triple("from", listOf("a", "letter"), -2.071385680),
            Triple("form", listOf("a", "letter"), -10.317768384),
            // Two words before that were never counted together.
            Triple("sunday", listOf("hiking", "on"), -5.724962948),
            Triple("sunday", listOf("hiking", "in"), -10.939369462),
            Triple("my", listOf("letter", "from"), -4.737318857),
            Triple("my", listOf("letter", "form"), -6.437111445),
            // One word before.
            Triple("of", listOf("thinking"), -2.226423732),
            Triple("od", listOf("thinking"), -13.404173041),
            Triple("you", listOf("thank"), -0.199207174),
            Triple("tou", listOf("thank"), -13.944005169),
            Triple("it's", listOf("i", "think"), -3.440598020),
            Triple("be", listOf("i'd"), -2.657322678),
            // A word before that no table counted says nothing.
            Triple("here", listOf("zzyzx"), -6.228364768),
            Triple("here", listOf("zzyzx", "is"), -6.683394257),
            Triple("here", listOf("is", "zzyzx"), -6.228364768),
        )
        for ((word, before, nats) in expected) {
            assertEquals(nats, chance.after(before)(word), 1e-6, "$before $word")
        }
    }

    @Test
    fun `only the last two words count, and the chances of all words come to about one`() {
        val list = EvalKeyboard.parseDict(EvalKeyboard.dictFile("en.json").readText())
            .entries.sortedByDescending { it.value }.map { it.key.lowercase() }
        val places = HashMap<String, Int>()
        list.forEachIndexed { place, word -> places.putIfAbsent(word, place) }
        val chance = chanceOf(places)
        assertEquals(chance.after(listOf("just", "got"))("home"), chance.after(listOf("we", "just", "got"))("home"))
        assertTrue(abs(list.toSet().sumOf { exp(chance.alone(it)) } - 0.93) < 0.02)
        // After a common word, what the tables left out is cut to what they could have left out.
        assertTrue(list.toSet().sumOf { exp(chance.after(listOf("of"))(it)) } in 0.7..1.2)
    }

    @Test
    fun `a sentence begins with the words people begin one with`() {
        val list = EvalKeyboard.parseDict(EvalKeyboard.dictFile("en.json").readText())
            .entries.sortedByDescending { it.value }.map { it.key.lowercase() }
        val places = HashMap<String, Int>()
        list.forEachIndexed { place, word -> places.putIfAbsent(word, place) }
        val chance = chanceOf(places)
        fun more(word: String) = chance.after(WordChance.SENTENCE_START)(word) - chance.alone(word)
        for (word in listOf("hi", "did", "thanks", "sorry", "hey", "lol", "nope")) assertTrue(more(word) > 1.2, "$word ${more(word)}")
        for (word in listOf("of", "than", "roman", "zzyzx")) assertTrue(more(word) in -1.3..0.0, "$word ${more(word)}")
        assertTrue(abs(list.toSet().sumOf { exp(chance.after(WordChance.SENTENCE_START)(it)) } - 0.96) < 0.05)
        // The word after the first is told by the first alone.
        assertEquals(chance.after(listOf("thank"))("you"), chance.after(WordChance.SENTENCE_START + "thank")("you"))
    }
}
