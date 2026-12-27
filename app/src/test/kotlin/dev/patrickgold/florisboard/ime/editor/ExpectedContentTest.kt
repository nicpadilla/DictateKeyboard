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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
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

    private fun reported(cursor: Int) = queue.popUntilOrNull { it.selection == EditorRange.cursor(cursor) }

    @Test
    fun `a delayed replacement selection must match both ends and counts only once`() {
        val first = EditorRange(3, 11)
        val second = EditorRange(12, 19)
        queue.replaced(first)
        queue.replaced(second)
        assertFalse(queue.takeReplacement(EditorRange(4, 11)))
        assertFalse(queue.takeReplacement(EditorRange(3, 10)))
        assertTrue(queue.takeReplacement(first))
        assertFalse(queue.takeReplacement(first))
        assertTrue(queue.takeReplacement(second))
        queue.replaced(first)
        queue.clear()
        assertFalse(queue.takeReplacement(first))
    }

    @Test
    fun `a field that never reports its temporary selections forgets old ranges`() {
        repeat(100) { queue.replaced(EditorRange(it, it + 2)) }
        assertFalse(queue.takeReplacement(EditorRange(0, 2)))
        assertTrue(queue.takeReplacement(EditorRange(99, 101)))
    }

    @Test
    fun `suggestions keep the latest key when the editor answers an earlier one`() {
        val first = written("w")
        val second = written("wo")
        queue.push(first)
        queue.push(second)
        assertEquals(second, queue.typingContentFlow.value)
        assertEquals(first, reported(1))
        queue.updateTypingContent(first)
        assertEquals(second, queue.typingContentFlow.value)
        assertEquals(second, reported(2))
        queue.updateTypingContent(second)
        assertEquals(second, queue.typingContentFlow.value)
        assertNull(queue.peekNewestOrNull())
        queue.updateTypingContent(first)
        assertEquals(first, queue.typingContentFlow.value, "a later edit from the app wins")
    }

    @Test
    fun `same length changes reach the strip and clearing the field drops all pending text`() {
        val word = written("So work ")
        val next = written("So work\n")
        queue.push(word)
        assertTrue(queue.pushOver(next, EditorContent.Unspecified))
        assertEquals(next, queue.typingContentFlow.value)
        queue.clear()
        assertNull(queue.peekNewestOrNull())
        assertEquals(EditorContent.Unspecified, queue.typingContentFlow.value)
    }

    @Test
    fun `a silent field only retains recent edits`() {
        for (length in 1..100) queue.push(written("a".repeat(length)))
        assertEquals(100, queue.peekNewestOrNull()?.selection?.start)
        assertEquals(69, queue.popUntilOrNull { true }?.selection?.start)
        assertEquals(100, reported(100)?.selection?.start)
        assertNull(queue.peekNewestOrNull())
    }

    @Test
    fun `only a different cursor after overflow needs a new read from the app`() {
        queue.push(written("one"))
        assertNull(queue.latestAfterOverflow(EditorRange.cursor(0)))
        for (length in 4..80) queue.push(written("a".repeat(length)))
        val latest = written("a".repeat(80))
        assertEquals(latest, queue.latestAfterOverflow(EditorRange.cursor(3)))
        assertEquals(latest, queue.latestAfterOverflow(EditorRange.cursor(76)))
        assertNull(queue.latestAfterOverflow(EditorRange.cursor(80)))
        assertNull(queue.latestAfterOverflow(EditorRange(3, 4)))
        assertEquals(latest, reported(80))
        queue.push(written("next"))
        assertNull(queue.latestAfterOverflow(EditorRange.cursor(0)))
        for (length in 1..50) queue.push(written("b".repeat(length)))
        queue.clear()
        queue.push(written("new field"))
        assertNull(queue.latestAfterOverflow(EditorRange.cursor(0)))
    }

    @Test
    fun `a tap in pending text can return to the last position the app reported`() {
        val pending = written("I need to ")
        assertEquals(EditorRange.cursor(0), pending.cursorAfterTap("", "I need to "))
        assertEquals(EditorRange.cursor(7), pending.cursorAfterTap("I need ", "to "))
        val middle = pending.copy(localSelection = EditorRange.cursor(7))
        assertEquals(EditorRange.cursor(10), middle.cursorAfterTap("I need to ", ""))
        val long = written("a".repeat(253) + "to ").copy(offset = 300)
        assertEquals(EditorRange.cursor(553), long.cursorAfterTap("a".repeat(256), "to "))
    }

    @Test
    fun `leave an unchanged cursor a selection an edit and a short read alone`() {
        val pending = written("I need to ")
        assertNull(pending.cursorAfterTap("I need to ", ""))
        assertNull(pending.cursorAfterTap("I need", "to "))
        assertNull(pending.cursorAfterTap("I need ", "go "))
        assertNull(pending.cursorAfterTap("I go ", "to "))
        assertNull(pending.copy(localSelection = EditorRange(2, 6)).cursorAfterTap("I need ", "to "))
        assertNull(written("x".repeat(129)).cursorAfterTap("x", "x".repeat(128)))
        assertNull(pending.copy(offset = 300).cursorAfterTap("I need ", "to "))
    }

    @Test
    fun `the text window keeps a whole emoji at its edge or drops it`() {
        val suffix = "a".repeat(254)
        val emoji = "\uD83D\uDE42"
        assertEquals("word", "word".recentBeforeCursor())
        assertEquals(emoji + suffix, ("earlier" + emoji + suffix).recentBeforeCursor())
        assertEquals(suffix + "b", ("earlier" + emoji + suffix + "b").recentBeforeCursor())
    }

    @Test
    fun `trust a composing region only after the field reports it`() {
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
    fun `a coalesced report after finishing a word says nothing about the next field`() {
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
    fun `Shift sees the new line before the app reports Enter and only for the first letter`() {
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
    fun `line breaks in a silent field keep the whole cursor position and only the latest text`() {
        var field = written("abc here").copy(offset = 300, localSelection = EditorRange.cursor(3))
        repeat(400) { field = requireNotNull(field.enter()) }
        assertEquals("\n".repeat(256), field.textBeforeSelection)
        assertEquals(" here", field.textAfterSelection)
        assertEquals(EditorRange.cursor(703), field.selection)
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
    fun `the report of the picked word finds the line break behind it`() {
        queue.push(written("So wo"))
        queue.push(written("So work "))
        assertTrue(queue.pushOver(written("So work\n"), written("So work ")))

        assertEquals("So work\n", queue.peekNewestOrNull()?.text)
        assertEquals("So wo", reported(5)?.text)
        assertEquals("So work\n", reported(8)?.text)
        assertNull(queue.peekNewestOrNull(), "nothing more is reported, so nothing may be waited for")
    }

    @Test
    fun `the first letter of the new line is not taken for the line break`() {
        queue.push(written("So work "))
        queue.pushOver(written("So work\n"), written("So work "))
        queue.push(written("So work\nT"))

        assertEquals("So work\nT", reported(9)?.text)
    }

    @Test
    fun `with no report on its way there is nothing to replace`() {
        assertFalse(queue.pushOver(written("So work\n"), written("So work ")))
        assertNull(queue.peekNewestOrNull(), "a content nobody reports would be waited for until the next key")
    }

    @Test
    fun `a different cursor position still needs its own report`() {
        assertTrue(queue.pushOver(written("So work\n"), written("So wo")))
        assertEquals("So work\n", reported(8)?.text)
        assertNull(queue.peekNewestOrNull())
    }

    @Test
    fun `closing the field before a read starts leaves no suggestion or composing mark`() = runBlocking {
        queue.read(this, { error("The closed field was read") }) { error("The closed field was published") }
        queue.clear()
        yield()
        assertEquals(EditorContent.Unspecified, queue.typingContentFlow.value)
    }

    @Test
    fun `a later cursor report supersedes a slow answer from the same position`() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        val accepted = mutableListOf<String>()
        queue.read(this, {
            // Some providers finish their lookup even after cancellation.
            withContext(NonCancellable) { finish.await() }
            written("old")
        }) { accepted.add(it.text.toString()) }
        yield()
        queue.read(this, { written("new") }) { accepted.add(it.text.toString()) }
        finish.complete(Unit)
        yield()
        assertEquals(listOf("new"), accepted)
    }

    @Test
    fun `a write or a lost cursor also invalidates the pending answer`() = runBlocking {
        val accepted = mutableListOf<String>()
        fun request() = queue.read(this, { written("old") }) { accepted.add(it.text.toString()) }
        request()
        queue.push(written("new"))
        yield()
        queue.clear()
        request()
        queue.pushOver(written("new"), written("old"))
        yield()
        request()
        queue.cancelRead()
        yield()
        assertEquals(emptyList(), accepted)
    }
}
