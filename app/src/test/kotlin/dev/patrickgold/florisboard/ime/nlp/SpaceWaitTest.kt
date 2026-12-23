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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** [SpaceWait] with [awaitAnswerAtSpace], on the test scheduler's clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpaceWaitTest {
    private val spaceWait = SpaceWait()

    /**
     * Ends a word whose answer comes [answerAfterMs] from now, null for never; returns the answer that was taken and
     * how long the key stood still for it.
     */
    private suspend fun TestScope.space(
        answerAfterMs: Long?,
        isWarm: Boolean,
        language: String = "en",
    ): Pair<String?, Long> {
        val answer = CompletableDeferred<String?>()
        if (answerAfterMs == 0L) answer.complete("the")
        else if (answerAfterMs != null) backgroundScope.launch { delay(answerAfterMs); answer.complete("the") }
        val pressed = currentTime
        val taken = awaitAnswerAtSpace(
            newest = { answer }, isForThisWord = { true }, answerOf = { it }, mayAsk = false, ask = {},
            maxWaitMs = spaceWait.limitMs(language, isWarm),
        )
        val waited = currentTime - pressed
        spaceWait.waited(waited)
        return taken to waited
    }

    @Test
    fun `once the language is read, every word may wait as long as ever`() = runTest {
        repeat(5) { assertEquals(null to 200L, space(answerAfterMs = null, isWarm = true)) }
    }

    @Test
    fun `the first word after a start is waited for longer`() = runTest {
        assertEquals("the" to 350L, space(answerAfterMs = 350, isWarm = false))
    }

    @Test
    fun `all words typed while the language is being read wait 400 ms together`() = runTest {
        assertEquals("the" to 150L, space(answerAfterMs = 150, isWarm = false))
        assertEquals("the" to 150L, space(answerAfterMs = 150, isWarm = false))
        assertEquals(null to 100L, space(answerAfterMs = 150, isWarm = false))
        repeat(3) { assertEquals(null to 20L, space(answerAfterMs = null, isWarm = false)) }
        assertEquals(null to 200L, space(answerAfterMs = null, isWarm = true), "as ever once it is read")
    }

    @Test
    fun `an answer that is there is taken when nothing is left to wait with`() = runTest {
        space(answerAfterMs = null, isWarm = false)
        assertEquals("the" to 0L, space(answerAfterMs = 0, isWarm = false))
    }

    @Test
    fun `another language starts afresh, and so does one that is read again`() = runTest {
        assertEquals(null to 400L, space(answerAfterMs = null, isWarm = false))
        assertEquals(null to 400L, space(answerAfterMs = null, isWarm = false, language = "de"))
        space(answerAfterMs = 0, isWarm = true, language = "de")
        assertEquals(null to 400L, space(answerAfterMs = null, isWarm = false, language = "de"))
    }
}
