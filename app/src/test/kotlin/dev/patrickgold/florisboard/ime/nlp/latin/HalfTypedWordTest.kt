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
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Which of the words Space would write are marked in the strip at once, and which only once the typing pauses, as the
 * next letter may make them needless ([SuggestionCandidate.mayStillGrow]).
 */
class HalfTypedWordTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.reset()
    }

    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    private fun LatinLanguageProvider.strip(
        before: String,
        typed: String,
        subtype: Subtype = Subtype.DEFAULT,
    ): List<SuggestionCandidate> {
        TouchTrace.reset()
        val text = before + typed
        val composing = EditorRange(before.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { suggest(subtype, content, maxCandidates, true, isPrivateSession = false) }
    }

    private fun LatinLanguageProvider.taken(before: String, typed: String): SuggestionCandidate =
        assertNotNull(strip(before, typed).firstOrNull { it.isEligibleForAutoCommit }, "`$typed` stays")

    @Test
    fun `what no word begins with is marked at once`() {
        for ((typed, meant) in listOf("hte" to "the", "becuase" to "because", "tomrrow" to "tomorrow")) {
            val taken = provider.taken("We will see it ", typed)
            assertEquals(meant, taken.text)
            assertFalse(taken.mayStillGrow, typed)
        }
    }

    @Test
    fun `half of a word waits, whichever rule changes it`() {
        // On the way to `replacing`, `having` and `important`: the last one is the apostrophe's, not the corrector's.
        for ((before, typed, now) in listOf(
            Triple("They are ", "replac", "replace"), Triple("They ", "hav", "have"), Triple("They are ", "im", "I'm"),
        )) {
            val taken = provider.taken(before, typed)
            assertEquals(now, taken.text)
            assertTrue(taken.mayStillGrow, typed)
        }
    }

    @Test
    fun `half of a word of the user's own waits, too`() {
        val host = ShippedHost(prefs)
        host.learned.promote("Tahtinen", entryId = 0, locale = "en")
        val taken = LatinLanguageProvider(host).taken("We will see it ", "taht")
        assertEquals("that", taken.text)
        assertTrue(taken.mayStillGrow)
    }

    @Test
    fun `other languages mark what they take at once, as before`() {
        val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        val strip = provider.strip("Das ist ein ", "haus", german)
        assertTrue(strip.none { it.mayStillGrow }, "$strip")
    }

    @Test
    fun `a word's own apostrophe form is no longer word`() {
        val index = TouchBeamDecoder.PrefixIndex(
            arrayOf("dog", "dog's", "dont's", "hat", "hat's", "hatch", "hat-trick").sortedArray(),
        )
        assertTrue(index.anyLongerThan("ha"))
        assertTrue(index.anyLongerThan("hat"))
        assertFalse(index.anyLongerThan("dog"))
        assertFalse(index.anyLongerThan("hatch"))
        assertFalse(index.anyLongerThan("cat"))
    }
}
