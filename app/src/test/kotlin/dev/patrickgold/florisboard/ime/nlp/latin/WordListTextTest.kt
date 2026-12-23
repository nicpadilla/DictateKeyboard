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

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** [WordListText]: what it reads by hand has to be what the JSON reader makes of the same text, the order included. */
class WordListTextTest {
    private fun byTheJsonReader(text: String): List<Pair<String, Int>> =
        Json.decodeFromString<Map<String, Int>>(text).toList()

    @Test
    fun `the lists here are read as the JSON reader reads them`() {
        for (name in listOf("en.json", "de.json")) {
            val text = EvalKeyboard.dictFile(name).readText()
            assertEquals(byTheJsonReader(text), WordListText.parse(text).toList(), name)
        }
    }

    @Test
    fun `however a list is written, it is read`() {
        val lists = listOf(
            """{}""",
            """{"de":255}""",
            """{"de":255,"j'aime":170,"Łódź":3,"नमस्ते":0}""",
            """{"de":255,"je":255,"de":12}""",
            "{\"de\":255,\"je\":254}\n",
            """{"de": 255, "je": 254}""",
            "{\n  \"de\": 255,\n  \"je\": 254\n}",
            """ {"de":255}""",
            """{"d\u0065":255,"a\"b":1,"c\\":2}""",
            """{"de":-1}""",
            """{"de":2147483647}""",
        )
        for (text in lists) assertEquals(byTheJsonReader(text), WordListText.parse(text).toList(), text)
    }

    @Test
    fun `what is no list, or only the start of one, is refused`() {
        val list = """{"de":255,"je":255}"""
        for (end in 0 until list.length) assertFails(list.take(end)) { WordListText.parse(list.take(end)) }
        val broken = listOf(
            "$list}", "${list}x", "[]", """{"de":}""", """{"de":2.5}""", """{"de":99999999999}""", """{"de":"255"}x""",
        )
        for (text in broken) assertFails(text) { WordListText.parse(text) }
    }
}
