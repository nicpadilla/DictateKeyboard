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

/** The folded view of a word list ([LowerIndex]): which word answers for a key, and where it stands in the list. */
class LowerIndexTest {

    @Test
    fun `a word's place is its place in the list, the most frequent first`() {
        // Not in falling frequency, as a downloaded list may come: words as frequent as each other keep their order.
        val index = LowerIndex.of("en", linkedMapOf("Paris" to 170, "the" to 255, "it's" to 240, "teh" to 170, "a" to 255))
        assertEquals(listOf(0, 1, 2, 3, 4), listOf("the", "a", "it's", "paris", "teh").map { index.placeOf(it) })
        assertEquals(-1, index.placeOf("Paris"), "asked by the folded key, as everything here")
        assertEquals(-1, index.placeOf("thx"))
        assertEquals(-1, LowerIndex.EMPTY.placeOf("the"))
    }

    @Test
    fun `spellings that share a key share the most frequent one's place`() {
        val index = LowerIndex.of("fr", linkedMapOf("à" to 250, "de" to 255, "a" to 252))
        assertEquals(1, index.placeOf(index.fold("à")))
        assertEquals("a", index.canonical[index.fold("à")])
        assertEquals(listOf("a", "à"), index.formsOf(index.fold("à")))
    }

    @Test
    fun `the shipped English list gives every word its own place`() {
        val list = EvalKeyboard.parseDict(EvalKeyboard.dictFile("en.json").readText())
        val index = LowerIndex.of("en", list)
        assertEquals(list.keys.indices.toSet(), list.keys.map { index.placeOf(index.fold(it)) }.toSet())
    }
}
