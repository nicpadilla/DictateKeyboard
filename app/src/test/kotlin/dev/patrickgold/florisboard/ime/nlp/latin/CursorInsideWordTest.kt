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
import dev.patrickgold.florisboard.ime.editor.isInFrontOfAnotherWord
import dev.patrickgold.florisboard.ime.editor.withCursorBehindWord
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the strip is asked where the cursor was put into a word that stands already, `|` in the texts here. */
class CursorInsideWordTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    @AfterTest
    fun forgetTaps() = TouchTrace.reset()

    /** As the editor reports it: the composing word ends at the cursor. */
    private fun contentOf(marked: String, offset: Int = 0): EditorContent {
        val at = marked.indexOf('|')
        val before = marked.take(at)
        val word = before.takeLastWhile { it.isLetter() || it == '\'' }
        val range = if (word.isEmpty()) EditorRange.Unspecified else EditorRange(at - word.length, at)
        return EditorContent(marked.removeRange(at, at + 1), offset, EditorRange.cursor(at), range, range)
    }

    private fun strip(content: EditorContent): List<String> =
        runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
            .map { it.text.toString() }

    private fun type(word: String) {
        TouchTrace.reset()
        for (c in word) {
            TouchTrace.markPendingExact()
            TouchTrace.commit(c.toString())
        }
    }

    @Test
    fun `the word goes on behind the cursor`() {
        val content = assertNotNull(contentOf("That is wi|erd stuff", offset = 40).withCursorBehindWord())
        assertEquals("wierd", content.composingText)
        assertEquals("wierd", content.currentWordText)
        assertEquals("That is wierd", content.textBeforeSelection)
        assertEquals(" stuff", content.textAfterSelection)
        assertEquals(EditorRange(48, 53), content.composing)
        assertEquals("do'nt", contentOf("I do|'nt know").withCursorBehindWord()?.composingText)
    }

    @Test
    fun `a word that ends at the cursor is asked about as it is`() {
        for (text in listOf("That is wierd| stuff", "That is wierd|", "That is |wierd", "wierd|, that")) {
            assertNull(contentOf(text).withCursorBehindWord(), text)
        }
    }

    @Test
    fun `the strip offers the right word wherever in the wrong one the cursor stands`() {
        for ((text, meant) in listOf(
            "That is wi|erd stuff" to "weird", "That is wier|d stuff" to "weird",
            "Please confirm recie|pt of it" to "receipt", "We went to the restau|rent" to "restaurant",
            "I will se|e you tommo|row".replaceFirst("|", "") to "tomorrow",
        )) {
            val whole = assertNotNull(contentOf(text).withCursorBehindWord(), text)
            assertTrue(meant in strip(whole).take(3), "$text: ${strip(whole)}")
        }
    }

    @Test
    fun `a word typed in front of another is no half of it`() {
        type("jus")
        assertTrue(contentOf("please jus|call me").isInFrontOfAnotherWord())
        // An older word, into which a letter was typed or nothing at all, and the usual word at the end of the text.
        type("e")
        assertFalse(contentOf("That is wie|rd stuff").isInFrontOfAnotherWord())
        type("jus")
        assertFalse(contentOf("please jus|").isInFrontOfAnotherWord())
        assertFalse(contentOf("please jus| call").isInFrontOfAnotherWord())
    }
}
