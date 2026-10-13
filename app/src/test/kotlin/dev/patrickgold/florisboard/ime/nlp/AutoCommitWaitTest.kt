/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * How Space takes the answer for the word it ends (keyboards phase 4b) — when it waits, when it asks, what it does
 * when the request it waits on is replaced — on the test scheduler's clock, so the times below are exact.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoCommitWaitTest {

    /** A request for suggestions, standing in for the keyboard's: the word it was made for, and its answer. */
    private class Request(val word: String) {
        val answer = CompletableDeferred<String?>()
    }

    /** The keyboard's side of the wait: its newest request, and the requests Space makes itself. */
    private class Keyboard(private val scope: TestScope, var newest: Request?, private val onAsk: (Request) -> Unit = {}) {
        var asks = 0

        suspend fun space(word: String, mayAsk: Boolean = true): Pair<String?, Long> {
            val start = scope.currentTime
            val taken = awaitAnswerAtSpace(
                newest = { newest },
                isForThisWord = { it.word == word },
                answerOf = { it.answer },
                mayAsk = mayAsk,
                ask = {
                    asks++
                    newest = Request(word).also(onAsk)
                },
            )
            return taken to scope.currentTime - start
        }
    }

    private fun answered(word: String, answer: String?) = Request(word).also { it.answer.complete(answer) }

    @Test
    fun `the wait is 200 ms`() {
        assertEquals(200L, AUTO_COMMIT_WAIT_MS)
    }

    @Test
    fun `an answer already there is taken without waiting or asking`() = runTest {
        val keyboard = Keyboard(this, answered("yurt", "hurt"))
        assertEquals("hurt" to 0L, keyboard.space("yurt"))
        assertEquals(0, keyboard.asks)
    }

    @Test
    fun `an answer that marks nothing is no reason to wait`() = runTest {
        assertEquals(null to 0L, Keyboard(this, answered("yurt", null)).space("yurt"))
    }

    @Test
    fun `Space waits for an answer on its way, as long as it comes within the limit`() = runTest {
        val request = Request("yurt")
        launch {
            delay(150)
            request.answer.complete("hurt")
        }
        assertEquals("hurt" to 150L, Keyboard(this, request).space("yurt"))
    }

    @Test
    fun `Space stops waiting at the limit and takes nothing`() = runTest {
        assertEquals(null to AUTO_COMMIT_WAIT_MS, Keyboard(this, Request("yurt")).space("yurt"))
    }

    @Test
    fun `an answer later than the limit is not taken`() = runTest {
        val request = Request("yurt")
        launch {
            delay(AUTO_COMMIT_WAIT_MS + 50)
            request.answer.complete("hurt")
        }
        assertEquals(null to AUTO_COMMIT_WAIT_MS, Keyboard(this, request).space("yurt"))
    }

    @Test
    fun `Space asks for a word nobody has asked about yet, and waits for that`() = runTest {
        // The newest request is for the word without its last letter, which has not reached the editor yet.
        val keyboard = Keyboard(this, answered("yur", null)) { asked ->
            launch {
                delay(30)
                asked.answer.complete("hurt")
            }
        }
        assertEquals("hurt" to 30L, keyboard.space("yurt"))
        assertEquals(1, keyboard.asks)
    }

    @Test
    fun `Space does not ask where it may not, nor where nothing may be taken`() = runTest {
        val heldBack = Keyboard(this, answered("yur", null))
        assertEquals(null to 0L, heldBack.space("yurt", mayAsk = false), "a glide's word, say")
        assertEquals(0, heldBack.asks)
        val cleared = Keyboard(this, null)
        assertEquals(null to 0L, cleared.space("yurt"), "suggestions cleared")
        assertEquals(0, cleared.asks)
    }

    @Test
    fun `Space asks once only`() = runTest {
        // An ask that does not end up as this word's request — a newer one for another state took its place.
        val keyboard = Keyboard(this, answered("yur", null))
        val taken = awaitAnswerAtSpace(
            newest = { keyboard.newest },
            isForThisWord = { it.word == "yurt" },
            answerOf = { it.answer },
            mayAsk = true,
            ask = {
                keyboard.asks++
                keyboard.newest = Request("yu")
            },
        )
        assertEquals(null, taken)
        assertEquals(1, keyboard.asks)
    }

    @Test
    fun `a request replaced while Space waits is followed to the newer one, within the same limit`() = runTest {
        val first = Request("yurt")
        val keyboard = Keyboard(this, first)
        launch {
            // Learning the previous word asks again for the word being typed: the request is replaced.
            delay(50)
            val second = Request("yurt")
            keyboard.newest = second
            first.answer.cancel()
            delay(70)
            second.answer.complete("hurt")
        }
        assertEquals("hurt" to 120L, keyboard.space("yurt"))
        assertEquals(0, keyboard.asks)
    }

    @Test
    fun `a request replaced by one for an earlier state lets Space ask for its word after all`() = runTest {
        val first = Request("yurt")
        val keyboard = Keyboard(this, first) { asked ->
            launch {
                delay(30)
                asked.answer.complete("hurt")
            }
        }
        launch {
            delay(50)
            keyboard.newest = Request("yur")
            first.answer.cancel()
        }
        assertEquals("hurt" to 80L, keyboard.space("yurt"))
        assertEquals(1, keyboard.asks)
    }

    @Test
    fun `however often the request is replaced, the wait ends at the limit`() = runTest {
        val first = Request("yurt")
        val keyboard = Keyboard(this, first)
        launch {
            delay(50)
            val second = Request("yurt")
            keyboard.newest = second
            first.answer.cancel()
            delay(70)
            keyboard.newest = Request("yurt")
            second.answer.cancel()
        }
        assertEquals(null to AUTO_COMMIT_WAIT_MS, keyboard.space("yurt"))
    }

    @Test
    fun `a request given up and not replaced ends the wait when it is given up`() = runTest {
        val only = Request("yurt")
        launch {
            delay(30)
            only.answer.cancel()
        }
        assertEquals(null to 30L, Keyboard(this, only).space("yurt", mayAsk = false))
    }

    private fun composing(word: String, before: String = "we stayed in a "): EditorContent {
        val text = before + word
        val range = if (word.isEmpty()) EditorRange.Unspecified else EditorRange(before.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    @Test
    fun `Space may ask for the suggestion of a word being typed`() {
        assertTrue(mayAskAtSpace(composing("yurt"), heldBack = false))
    }

    @Test
    fun `Space may not ask for a word held back on purpose, or where there is no word`() {
        assertFalse(mayAskAtSpace(composing("yurt"), heldBack = true), "a glide's word stands as committed")
        assertFalse(mayAskAtSpace(composing(""), heldBack = false), "nothing is being typed")
        val selected = composing("yurt").let { it.copy(localSelection = EditorRange(0, it.text.length)) }
        assertFalse(mayAskAtSpace(selected, heldBack = false), "a selection is not a word being ended")
    }
}
