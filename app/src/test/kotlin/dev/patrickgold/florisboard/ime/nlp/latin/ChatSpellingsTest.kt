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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatSpellingsTest {

    @Test
    fun `short forms of chat are meant as typed`() {
        for (word in listOf("ur", "thx", "idk", "tryna", "shoulda", "bae", "goin", "merica", "xo", "ie")) {
            assertTrue(word in ChatSpellings, word)
        }
    }

    @Test
    fun `what thumbs hit by mistake more often than people mean it is not among them`() {
        // `yo` is `you` cut short, `tat` is `that`, `ne` is `me`, `nt` is `not`, `fro` is `for`, `hoe` is `how`: left to
        // the words around them.
        for (word in listOf("yo", "tat", "ne", "nt", "bt", "mu", "ee", "dun", "wit", "hw", "teh", "adn", "fro", "hoe", "tot")) {
            assertFalse(word in ChatSpellings, word)
        }
    }

    @Test
    fun `none is a contraction the keyboard restores`() {
        for (word in listOf("dont", "cant", "yall", "cmon", "thats", "youre", "wont")) assertFalse(word in ChatSpellings, word)
    }
}
