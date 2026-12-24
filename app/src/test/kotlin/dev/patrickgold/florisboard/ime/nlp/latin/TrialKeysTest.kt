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

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the typing log is told of the hands (keyboards project, phase 11), by [TouchTrace] as on the keyboard. */
class TrialKeysTest {
    @BeforeTest
    fun start() {
        KeyProximityInfo.install(EvalKeyboard.layout)
        TrialKeys.isOn = true
        TouchTrace.forget()
    }

    @AfterTest
    fun end() {
        TouchTrace.forget()
        TrialKeys.isOn = false
        KeyProximityInfo.reset()
    }

    /** Types [keys] as the keyboard does, "⌫" for a backspace and a capital for a letter from the popup. */
    private fun type(keys: String) {
        for (key in keys) {
            if (key == TrialKeys.ERASED) {
                TouchTrace.pop()
                continue
            }
            val (x, y) = EvalKeyboard.centres.getValue(key.lowercaseChar())
            TouchTrace.pendingTap(x, y)
            if (key.isUpperCase()) TouchTrace.markPendingExact()
            TouchTrace.commit(key.toString())
        }
    }

    @Test
    fun `the letters the user erased are kept with their taps`() {
        type("hp⌫ome")
        TouchTrace.pendingTap(4.5f, 9f)
        val word = assertNotNull(TrialKeys.take(' '))
        assertEquals("hp⌫ome ", word.keys)
        assertTrue(word.hasEnd)
        val p = EvalKeyboard.centres.getValue('p')
        assertEquals(p, word.xs[1] to word.ys[1])
        assertTrue(word.xs[2].isNaN(), "a backspace lands nowhere")
        assertEquals(4.5f to 9f, word.xs[6] to word.ys[6], "the space")
        // And what the corrector goes by stays what it was.
        assertEquals(8, TouchTrace.pointsFor("home")?.size)
        assertNull(TrialKeys.take(' '), "taken once")
    }

    @Test
    fun `a letter from the popup and one of a hardware keyboard have no tap`() {
        type("hOme")
        TouchTrace.commit("s")
        val word = assertNotNull(TrialKeys.take())
        assertEquals("hOmes", word.keys)
        assertFalse(word.hasEnd)
        assertEquals(listOf(false, true, false, false, true), word.xs.map { it.isNaN() })
    }

    @Test
    fun `an apostrophe ends one word and goes on with another`() {
        type("don")
        assertEquals("don'", TrialKeys.take('\'', goesOn = true)?.keys)
        type("t")
        assertEquals("don't ", TrialKeys.take(' ')?.keys)
    }

    @Test
    fun `the strip is timed from the key it follows`() {
        TrialKeys.typed('a', now = 100)
        val first = TrialKeys.last()
        TrialKeys.typed('b', now = 150)
        val second = TrialKeys.last()
        TrialKeys.shown(second, now = 170)
        TrialKeys.shown(first, now = 180)
        TrialKeys.shown(second, now = 400) // asked again, as the editor reported the key back
        TrialKeys.typed('c', now = 500)
        val third = TrialKeys.last()
        val word = assertNotNull(TrialKeys.take(' ', now = 600))
        assertContentEquals(intArrayOf(80, 20, -1, -1), word.strip)
        assertEquals(100, word.firstAt)
        // An answer for a word that has ended is not taken for the next one's.
        TrialKeys.typed('d', now = 700)
        TrialKeys.shown(third, now = 710)
        assertContentEquals(intArrayOf(-1), TrialKeys.take()?.strip)
    }

    @Test
    fun `what the space waited belongs to one word`() {
        TrialKeys.typed('a')
        TrialKeys.waited(120, isAnswered = false)
        assertEquals(120 to true, TrialKeys.take(' ')?.let { it.waited to it.isLate })
        TrialKeys.typed('b')
        assertEquals(0 to false, TrialKeys.take(' ')?.let { it.waited to it.isLate })
    }

    @Test
    fun `a word of too many keys has none, and the next one has its own`() {
        repeat(TrialKeys.MAX_KEYS + 5) { TrialKeys.typed('a') }
        assertNull(TrialKeys.take(' '))
        TrialKeys.typed('b')
        assertEquals("b ", TrialKeys.take(' ')?.keys)
    }

    @Test
    fun `another field knows nothing of the last one's keys`() {
        type("secret")
        TouchTrace.forget()
        assertNull(TrialKeys.take(' '))
    }

    @Test
    fun `the keys of a word begin where they spell it`() {
        assertEquals(0, TrialKeys.startOf("home", "hp⌫ome"))
        assertEquals(0, TrialKeys.startOf("Home", "home"), "the capital is the shift key's")
        assertEquals(0, TrialKeys.startOf("home", "j⌫home"), "a first letter that was mended")
        assertEquals(3, TrialKeys.startOf("home", "cathome"), "after the cursor was put elsewhere")
        assertEquals(-1, TrialKeys.startOf("words", "⌫s"), "only finished here")
        assertEquals(-1, TrialKeys.startOf("", "a⌫"))
    }

    @Test
    fun `nothing is kept where the log is off`() {
        TrialKeys.isOn = false
        type("home")
        assertNull(TrialKeys.take(' '))
    }
}
