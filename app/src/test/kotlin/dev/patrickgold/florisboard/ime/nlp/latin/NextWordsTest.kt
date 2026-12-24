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

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the strip offers for the next word, on the shipped word list and tables. */
class NextWordsTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    private fun strip(text: String, word: String = ""): List<String> {
        val whole = text + word
        val range = if (word.isEmpty()) EditorRange.Unspecified else EditorRange(text.length, whole.length)
        val content = EditorContent(whole, 0, EditorRange.cursor(whole.length), range, range)
        return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
            .map { it.text.toString() }
    }

    @Test
    fun `the pronoun is offered with its capital`() {
        for (text in listOf("ok if ", "What do ", "that's what ")) {
            val offered = strip(text)
            assertTrue("I" in offered && "i" !in offered, "$text: $offered")
        }
        val typed = strip("so do ", "i")
        assertTrue("I" in typed && "i" !in typed, "$typed")
        // A tag is written as its owner writes it.
        assertTrue("i" in strip("so @", "i"))
    }

    @Test
    fun `it stays small for whoever writes without capitals`() {
        val was = prefs.correction.autoCapitalization.get()
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        try {
            assertTrue("i" in strip("ok if "))
            assertTrue("i" in strip("so do ", "i"))
        } finally {
            runBlocking { prefs.correction.autoCapitalization.set(was) }
        }
    }

    @Test
    fun `no word takes two places for its apostrophe`() {
        val strips = listOf("ok if ", "I think ", "because ", "hope ", "and ", "that ").map { strip(it) }
        for (offered in strips) {
            assertTrue(offered.none { '’' in it }, "$offered")
            assertEquals(offered.distinct(), offered)
        }
        assertTrue(strips.any { offered -> offered.any { '\'' in it } }, "$strips")
    }
}
