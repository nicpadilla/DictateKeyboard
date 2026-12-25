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

/** Which two words are one with two endings ([areEndingsOfOneWord]) or in two spellings ([areSpellingsOfOneWord]). */
class WordFormsTest {

    /** That [pairs] are one word by [areForms] and by no other rule, whichever comes first. */
    private fun check(areForms: ((String, String) -> Boolean)?, vararg pairs: String) {
        for (pair in pairs) {
            val (a, b) = pair.split('/')
            for (rule in listOf(::areEndingsOfOneWord, ::areSpellingsOfOneWord)) {
                assertEquals(rule == areForms, rule(a, b), pair)
                assertEquals(rule == areForms, rule(b, a), pair)
            }
        }
    }

    @Test
    fun `two endings of a word`() {
        check(
            ::areEndingsOfOneWord,
            "peeve/peeves", "election/elections", "excite/excited", "approves/approved", "ages/aged", "tries/tried",
            "loses/lose",
        )
    }

    @Test
    fun `the British and the American spelling of a word`() {
        check(
            ::areSpellingsOfOneWord,
            "centre/center", "litres/liters", "fibre/fiber", "colour/color", "neighbourhood/neighborhood",
            "favourite/favorite", "travelled/traveled", "counsellor/counselor", "instalment/installment",
            "fulfil/fulfill", "skilful/skillful", "judgement/judgment", "likeable/likable", "paediatric/pediatric",
            "diarrhoea/diarrhea",
        )
    }

    @Test
    fun `words that only look like such a pair`() {
        check(
            null,
            "it/its", "new/news", "her/hers", "good/goo", "need/nee", "les/less", "tire/tier", "four/for", "tour/tor",
            "filled/filed", "hello/helo", "pet/poet", "being/bing", "form/from", "thus/this", "word/words's",
            "same/same",
        )
    }
}
