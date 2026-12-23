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

/** How the table of spellings left as typed is read and searched; what the shipped one does is [ProtectionRulesTest]'s. */
class LeftAsTypedTest {

    private fun parse(text: String) = LeftAsTyped.parse(text.toByteArray())

    private val table = parse(
        """
        # the head
        # of the file
        ab
        abba
        davido
        tryna
        zz
        # among odd words
        habe
        jus
        """.trimIndent() + "\n",
    )

    @Test
    fun `every word of a class is found, the first and the last too`() {
        for (word in listOf("ab", "abba", "davido", "tryna", "zz")) {
            assertTrue(table.always(word), word)
            assertFalse(table.amongOddWords(word), word)
        }
        for (word in listOf("habe", "jus")) {
            assertTrue(table.amongOddWords(word), word)
            assertFalse(table.always(word), word)
        }
    }

    @Test
    fun `nothing else is, not the start of a word, a longer one or the head`() {
        for (word in listOf("", "a", "abb", "abbas", "davidos", "aa", "tryn", "zzz", "# the head", "#", "the", "ünder")) {
            assertFalse(table.always(word) || table.amongOddWords(word), word)
        }
    }

    @Test
    fun `an empty class holds nothing`() {
        val oneClass = parse("# head\nab\n# among odd words\n")
        assertTrue(oneClass.always("ab"))
        assertFalse(oneClass.amongOddWords("ab"))
        assertTrue(parse("# head\n# head\nab\n# odd\n").always("ab"))
    }

    @Test
    fun `a file cut short or without its second class is no table`() {
        for (text in listOf("", "\n", "# head\n", "# head\nab\n", "# head\nab\n# among odd words", "ab")) {
            assertFalse(parse(text).always("ab"), text)
        }
    }
}
