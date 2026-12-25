/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.ime.text.key.KeyCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** An undo counts only once the word it put back has stood (keyboards phase 4b). */
class PendingUndoTest {

    private val yurt = "yurt→hurt"

    @Test
    fun `with nothing held there is nothing to count`() {
        val pending = PendingUndo<String>()
        assertNull(pending.onKey('y'.code))
        assertNull(pending.release())
    }

    @Test
    fun `another backspace straight after drops the undo`() {
        val pending = PendingUndo<String>()
        pending.hold(yurt)
        assertNull(pending.onKey(KeyCode.DELETE), "held down, or the first of several deletes")
        assertNull(pending.onKey('y'.code), "and it stays dropped")
    }

    @Test
    fun `deleting a word straight after drops it too`() {
        val pending = PendingUndo<String>()
        pending.hold(yurt)
        assertNull(pending.onKey(KeyCode.DELETE_WORD))
        assertNull(pending.release())
    }

    @Test
    fun `cut out, or deleted by a swipe that presses no key, the word says nothing either`() {
        val cut = PendingUndo<String>()
        cut.hold(yurt)
        assertNull(cut.onKey(KeyCode.CLIPBOARD_CUT))
        assertNull(cut.release())
        val swiped = PendingUndo<String>()
        swiped.hold(yurt)
        swiped.onDelete()
        assertNull(swiped.onKey('y'.code))
    }

    @Test
    fun `typing on confirms the undo, once`() {
        val pending = PendingUndo<String>()
        pending.hold(yurt)
        assertEquals(yurt, pending.onKey('y'.code))
        assertNull(pending.onKey('u'.code), "counted once, not again on every key")
    }

    @Test
    fun `any other key confirms it`() {
        for (code in listOf(KeyCode.SPACE, KeyCode.ENTER, KeyCode.SHIFT, ','.code)) {
            val pending = PendingUndo<String>()
            pending.hold(yurt)
            assertEquals(yurt, pending.onKey(code), "key $code")
        }
    }

    @Test
    fun `finishing the word another way, or leaving the field, confirms it`() {
        val pending = PendingUndo<String>()
        pending.hold(yurt)
        assertEquals(yurt, pending.release(), "a word from the strip, a glide, the field closing")
        assertNull(pending.release())
    }

    @Test
    fun `where nothing ended the word, a letter goes on with it and drops the undo`() {
        for (code in listOf('l'.code, 'é'.code, 'я'.code, '7'.code, '\''.code, '’'.code, '-'.code)) {
            val pending = PendingUndo<String>()
            pending.hold("wor→for", isWordOpen = true)
            assertNull(pending.onKey(code), "wor on its way to world, key $code")
            assertNull(pending.release(), "and it stays dropped")
        }
        for (code in listOf(KeyCode.SPACE, KeyCode.ENTER, KeyCode.SHIFT, ','.code, '.'.code)) {
            val pending = PendingUndo<String>()
            pending.hold("wor→for", isWordOpen = true)
            assertEquals("wor→for", pending.onKey(code), "key $code")
        }
    }

    @Test
    fun `a word from the strip is written over an open word and behind any other`() {
        val pending = PendingUndo<String>()
        pending.hold("wor→for", isWordOpen = true)
        assertNull(pending.onPick())
        assertNull(pending.release())
        pending.hold(yurt)
        assertEquals(yurt, pending.onPick(), "the one held before says nothing about this one")
    }

    @Test
    fun `a second undo before any key confirms the first and waits itself`() {
        val pending = PendingUndo<String>()
        pending.hold(yurt)
        assertEquals(yurt, pending.hold("wend→end"), "the first one's word stood")
        assertNull(pending.onKey(KeyCode.DELETE), "the second is dropped by a delete")
    }
}
