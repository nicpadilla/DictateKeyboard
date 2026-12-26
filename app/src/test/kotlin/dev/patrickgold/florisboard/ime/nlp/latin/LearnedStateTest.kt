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
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the user's typing teaches, on the shipped word list and tables (keyboards project, phase 8): the word pairs they
 * wrote reach next-word prediction, and nothing else.
 */
class LearnedStateTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    // The decoder needs a keyboard; the evaluation's own stands in for one, at one pixel a key width.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.reset()
    }

    private fun content(prefix: String, word: String): EditorContent {
        val text = prefix + word
        val range = EditorRange(prefix.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    /** What the strip offers for [word] after [prefix], and which of it Space takes. */
    private fun strip(
        provider: LatinLanguageProvider,
        prefix: String,
        word: String,
        subtype: Subtype = Subtype.DEFAULT,
    ): List<Pair<String, Boolean>> = runBlocking {
        provider.suggest(subtype, content(prefix, word), provider.maxCandidates, true, true)
    }.map { it.text.toString() to it.isEligibleForAutoCommit }

    @Test
    fun `the pairs the user wrote feed next-word prediction, not the correction`() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        val alone = strip(provider, "He wore a blue ", "shrt")
        val privateBefore = strip(provider, "He wore a blue ", "")
        repeat(2) { host.learned.notePair("blue", "shirt", "en") }
        assertEquals(privateBefore, strip(provider, "He wore a blue ", ""), "incognito ignores personal predictions")
        val predicted = runBlocking {
            provider.suggest(Subtype.DEFAULT, content("He wore a blue ", ""), provider.maxCandidates, true, isPrivateSession = false)
        }
        val offered = predicted.map { it.text.toString() }
        assertTrue("shirt" in offered, "offered after `blue`: $offered")
        assertEquals(alone, strip(provider, "He wore a blue ", "shrt"))
    }

    @Test
    fun `German typing reads nothing learned, as every language but English`() {
        val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        val fresh = LatinLanguageProvider(ShippedHost(prefs))
        val host = ShippedHost(prefs)
        val taught = LatinLanguageProvider(host)
        for (lang in listOf("de", "en")) repeat(3) { host.learned.notePair("ich", "will", lang) }
        for ((prefix, word) in listOf(
            "Ich " to "wiel", "Das ist ein " to "Hasu", "Er " to "kommmt", "" to "Strasse", "Ich " to "weis",
            "Er sagte, " to "dsa", "Das ist " to "schon",
        )) {
            assertEquals(strip(fresh, prefix, word, german), strip(taught, prefix, word, german), word)
        }
    }
}
