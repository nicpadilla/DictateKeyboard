/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.editor

import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the editor's next report is answered with once Enter has taken the place of the space written
 * behind a picked word (issue #393).
 *
 * `So work ` and `So work⏎` have the cursor in the same spot, so the editor reports the two only once.
 * That report has to be answered with the text as it is by then: answered with the space, the first
 * letter of the new line is not a capital.
 */
class ExpectedContentTest {
    private val queue = AbstractEditorInstance.ExpectedContentQueue()

    private fun written(text: String) = EditorContent(
        text = text,
        offset = 0,
        localSelection = EditorRange.cursor(text.length),
        localComposing = EditorRange.Unspecified,
        localCurrentWord = EditorRange.Unspecified,
    )

    private suspend fun reported(cursor: Int) = queue.popUntilOrNull { it.selection == EditorRange.cursor(cursor) }

    @Test
    fun `trust a composing region only after the field reports it`() = runTest {
        val word = written("teh").copy(localComposing = EditorRange(0, 3))
        queue.push(word)
        assertFalse(queue.reportsComposing)
        assertNull(queue.reported(word.selection, EditorRange.Unspecified))
        assertFalse(queue.reportsComposing)

        queue.push(word)
        assertEquals(word, queue.reported(word.selection, word.composing))
        assertTrue(queue.reportsComposing)

        val space = written("the ")
        queue.push(space)
        assertEquals(space, queue.reported(space.selection, EditorRange.Unspecified))
        assertTrue(queue.reportsComposing, "a finished word should have no composing region")

        queue.push(word)
        assertNull(queue.reported(word.selection, EditorRange.Unspecified))
        assertFalse(queue.reportsComposing, "the editor ignored a region we asked it to set")
    }

    @Test
    fun `a coalesced report after finishing a word says nothing about the next field`() = runTest {
        val word = written("teh").copy(localComposing = EditorRange(0, 3))
        val done = written("the")
        queue.push(word)
        queue.reported(word.selection, word.composing)
        queue.push(word)
        queue.push(done)
        assertEquals(done, queue.reported(done.selection, EditorRange.Unspecified))
        assertTrue(queue.reportsComposing)
        queue.clear()
        assertFalse(queue.reportsComposing)
    }

    private val lines = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    private fun EditorContent.enter(type: Int = lines, action: Int = 0, app: String = "org.example.notes") =
        afterEnterKey(InputAttributes.wrap(type), ImeOptions.wrap(action), app)

    @Test
    fun `Shift sees the new line before the app reports Enter and only for the first letter`() = runTest {
        val word = written("So work").copy(localComposing = EditorRange(3, 7))
        queue.push(word)
        queue.push(requireNotNull(word.enter()))
        assertEquals(word, reported(7))
        assertEquals(written("So work\n"), queue.peekNewestOrNull())

        queue.push(written("So work\nT"))
        assertEquals(written("So work\n"), reported(8))
        assertEquals("So work\nT", queue.peekNewestOrNull()?.textBeforeSelection)
    }

    @Test
    fun `a line break replaces the selection and preserves the rest of a long field`() {
        val content = written("so work here").copy(offset = 300, localSelection = EditorRange(3, 7))
        val next = requireNotNull(content.enter())
        assertEquals("so \n here", next.text)
        assertEquals(EditorRange.cursor(304), next.selection)
    }

    @Test
    fun `a web field must ask for capitals and still gets no automatic correction on Enter`() {
        val web = lines or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        assertEquals(written("So work\n"), written("So work").enter(type = web))
        assertFalse(enterOnlyBreaksLine(InputAttributes.wrap(web), ImeOptions.wrap(0), asksForBreak = false, asKeyPress = false))
    }

    @Test
    fun `wait for Enter in fields that can send or run a command or do not use capitals`() {
        val word = written("So work")
        assertNull(word.enter(type = InputType.TYPE_NULL))
        assertNull(word.enter(type = InputType.TYPE_CLASS_TEXT))
        assertNull(word.enter(type = lines or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT))
        assertNull(word.enter(type = lines or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertNull(word.enter(action = EditorInfo.IME_ACTION_SEND))
        assertNull(word.enter(action = EditorInfo.IME_ACTION_SEARCH))
        assertNull(word.enter(app = "com.termux"))
        assertNull(EditorContent.Unspecified.enter())
    }

    @Test
    fun `the report of the picked word finds the line break behind it`() = runTest {
        queue.push(written("So wo"))
        queue.push(written("So work "))
        assertTrue(queue.pushOver(written("So work\n"), written("So work ")))

        assertEquals("So work\n", queue.peekNewestOrNull()?.text)
        assertEquals("So wo", reported(5)?.text)
        assertEquals("So work\n", reported(8)?.text)
        assertNull(queue.peekNewestOrNull(), "nothing more is reported, so nothing may be waited for")
    }

    @Test
    fun `the first letter of the new line is not taken for the line break`() = runTest {
        queue.push(written("So work "))
        queue.pushOver(written("So work\n"), written("So work "))
        queue.push(written("So work\nT"))

        assertEquals("So work\nT", reported(9)?.text)
    }

    @Test
    fun `with no report on its way there is nothing to replace`() = runTest {
        assertFalse(queue.pushOver(written("So work\n"), written("So work ")))
        assertNull(queue.peekNewestOrNull(), "a content nobody reports would be waited for until the next key")
    }

    @Test
    fun `a different cursor position still needs its own report`() = runTest {
        assertTrue(queue.pushOver(written("So work\n"), written("So wo")))
        assertEquals("So work\n", reported(8)?.text)
        assertNull(queue.peekNewestOrNull())
    }
}
