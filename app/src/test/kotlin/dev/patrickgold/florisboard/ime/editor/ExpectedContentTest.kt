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
