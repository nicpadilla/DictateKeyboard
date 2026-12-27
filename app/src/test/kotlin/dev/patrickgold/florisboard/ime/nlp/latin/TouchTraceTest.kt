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

/** The taps of the word being typed and of the one finished last, as `KeyboardManager` records them. */
class TouchTraceTest {
    @BeforeTest
    fun start() {
        KeyProximityInfo.install(EvalKeyboard.layout)
        TouchTrace.forget()
    }

    @AfterTest
    fun end() {
        TouchTrace.forget(TouchTrace.Place.BAR)
        TouchTrace.typeInto(TouchTrace.Place.APP)
        TouchTrace.forget()
        KeyProximityInfo.reset()
    }

    /** Types [word] with every tap [off] of a key to the right of its key; null for a hardware key. */
    private fun type(word: String, off: Float? = 0f) {
        for (ch in word) {
            if (off != null) EvalKeyboard.centres.getValue(ch.lowercaseChar()).let { (x, y) -> TouchTrace.pendingTap(x + off, y) }
            TouchTrace.commit(ch.toString())
        }
    }

    private fun finishedOffset(word: String): Float? =
        TouchTrace.finishedPointsFor(word)?.let { it[0] - EvalKeyboard.centres.getValue(word[0].lowercaseChar()).first }

    @Test
    fun `typing both sides of an apostrophe can settle the previous word`() {
        type("you")
        TouchTrace.wordContinues("you", '\'')
        TouchTrace.goOnFrom("")
        type("r")
        TouchTrace.goOnFrom("you'r")
        type("e")
        assertTrue(TouchTrace.wasTypedForContext("you're"))
        assertTrue(TouchTrace.wasTypedForContext("You’re"))
        assertFalse(TouchTrace.wasTypedForContext("they're"))
        assertFalse(TouchTrace.wasTypedForContext("you've"))
        assertFalse(TouchTrace.wasFullyTyped("you're"))
        assertNull(TouchTrace.pointsFor("you're"))
        TouchTrace.wordEnded()
        assertFalse(TouchTrace.wasTypedForContext("you're"))
        assertNull(TouchTrace.finishedAsKeyed("re"))
    }

    @Test
    fun `the last letter alone cannot make a pasted contraction count as typed`() {
        type("on")
        TouchTrace.wordContinues("don", '\'')
        type("t")
        assertFalse(TouchTrace.wasTypedForContext("don't"))
        TouchTrace.reset()
        type("don")
        TouchTrace.wordContinues("don", '’')
        TouchTrace.typeInto(TouchTrace.Place.BAR)
        type("t")
        assertFalse(TouchTrace.wasTypedForContext("don't"))
        TouchTrace.forget(TouchTrace.Place.BAR)
        TouchTrace.typeInto(TouchTrace.Place.APP)
        type("t")
        assertTrue(TouchTrace.wasTypedForContext("don't"))
        TouchTrace.forget()
        type("t")
        assertFalse(TouchTrace.wasTypedForContext("don't"))
    }

    @Test
    fun `a different composing word or backing over the mark clears the typed prefix`() {
        type("you")
        TouchTrace.wordContinues("you", '\'')
        type("r")
        TouchTrace.goOnFrom("they'r")
        type("e")
        assertFalse(TouchTrace.wasTypedForContext("you're"))
        assertFalse(TouchTrace.wasTypedForContext("they're"))
        TouchTrace.reset()
        type("you")
        TouchTrace.wordContinues("you", '\'')
        TouchTrace.pop()
        type("re")
        assertFalse(TouchTrace.wasTypedForContext("you're"))
    }

    @Test
    fun `the finished word keeps its taps while the next one is typed`() {
        type("form", 0.25f)
        val taps = TouchTrace.pointsFor("form")
        TouchTrace.wordEnded()
        assertNull(TouchTrace.pointsFor("form"), "no longer the word being typed")
        assertFalse(TouchTrace.wasFullyTyped("form"))
        type("my")
        assertContentEquals(taps, TouchTrace.finishedPointsFor("form"))
        assertContentEquals(taps, TouchTrace.finishedPointsFor("Form"), "its capital aside, as for the word being typed")
        assertNull(TouchTrace.finishedPointsFor("from"), "of that word alone")
        assertEquals(4, TouchTrace.pointsFor("my")?.size)
    }

    @Test
    fun `the finished word is known with the capitals its keys gave it`() {
        type("hus")
        assertNull(TouchTrace.finishedAsKeyed("Hus"), "not finished yet")
        TouchTrace.wordEnded()
        assertEquals("hus", TouchTrace.finishedAsKeyed("Hus"))
        assertNull(TouchTrace.finishedAsKeyed("his"), "of that word alone")
    }

    @Test
    fun `of two words spelled alike the later one's taps are kept`() {
        type("form", 0.25f)
        TouchTrace.wordEnded()
        type("form", -0.125f)
        assertEquals(0.25f, finishedOffset("form"), "the first, while the second is typed")
        TouchTrace.wordEnded()
        assertEquals(-0.125f, finishedOffset("form"))
    }

    @Test
    fun `a word not typed tap by tap has none, not even an earlier one's`() {
        type("form")
        TouchTrace.wordEnded()
        type("form", off = null)
        assertTrue(TouchTrace.wasFullyTyped("form"), "typed, on a hardware keyboard")
        TouchTrace.wordEnded()
        assertNull(TouchTrace.finishedPointsFor("form"))
        // A word gone back into with Backspace: only its new end is in the trace.
        type("form")
        TouchTrace.wordEnded()
        TouchTrace.pop()
        type("m")
        TouchTrace.wordEnded()
        assertNull(TouchTrace.finishedPointsFor("form"))
    }

    /** Types [word] behind [before], the part of it that stands there already, as the keyboard records it. */
    private fun typeAt(before: String, word: String) {
        for (i in word.indices) {
            EvalKeyboard.centres.getValue(word[i]).let { (x, y) -> TouchTrace.pendingTap(x, y) }
            TouchTrace.goOnFrom(before + word.take(i))
            TouchTrace.commit(word[i].toString())
        }
    }

    @Test
    fun `the next word keeps its taps where the last one went without the keyboard's deleting it`() {
        for (hardware in listOf(false, true)) {
            type("hello", if (hardware) null else 0f) // swiped away, sent by the app, or left by the cursor
            typeAt("", "form")
            assertTrue(TouchTrace.wasFullyTyped("form"))
            assertEquals(8, TouchTrace.pointsFor("form")?.size)
            TouchTrace.wordEnded()
            assertEquals(0f, finishedOffset("form"))
        }
    }

    @Test
    fun `a word is not cut while it is typed on, whatever its capitals`() {
        type("Fo")
        for ((composing, letter) in listOf("Fo" to "r", "FOR" to "m")) {
            TouchTrace.goOnFrom(composing)
            TouchTrace.commit(letter)
        }
        assertTrue(TouchTrace.wasFullyTyped("form"))
    }

    @Test
    fun `letters typed behind ones that stood there are not the whole word`() {
        typeAt("fo", "rm")
        assertFalse(TouchTrace.wasFullyTyped("form"))
        assertNull(TouchTrace.pointsFor("form"))
    }

    @Test
    fun `a second space keeps the word, and a word replaced or a new field does not`() {
        type("form")
        TouchTrace.wordEnded()
        TouchTrace.wordEnded()
        assertNotNull(TouchTrace.finishedPointsFor("form"))
        type("m")
        TouchTrace.reset()
        assertNotNull(TouchTrace.finishedPointsFor("form"), "the word being typed went, not the one before it")
        TouchTrace.forget()
        assertNull(TouchTrace.finishedPointsFor("form"))
    }

    @Test
    fun `the translate bar and the app's field keep their taps apart`() {
        type("won", 0.25f)
        TouchTrace.wordEnded()
        type("hon")
        TouchTrace.typeInto(TouchTrace.Place.BAR)
        assertNull(TouchTrace.finishedPointsFor("won"), "the bar knows nothing of it")
        type("hone", 0.1f)
        TouchTrace.wordEnded()
        type("an")
        TouchTrace.typeInto(TouchTrace.Place.APP)
        assertEquals(0.25f, finishedOffset("won")!!, 0.001f)
        type("e")
        assertEquals(8, TouchTrace.pointsFor("hone")?.size, "the word begun before the bar was opened")
        TouchTrace.typeInto(TouchTrace.Place.BAR)
        assertEquals(0.1f, finishedOffset("hone")!!, 0.001f)
        assertEquals(4, TouchTrace.pointsFor("an")?.size)
    }

    @Test
    fun `another field of the app leaves the word in the bar as it is`() {
        TouchTrace.typeInto(TouchTrace.Place.BAR)
        type("got")
        TouchTrace.wordEnded()
        type("hone")
        TouchTrace.forget()
        assertNotNull(TouchTrace.finishedPointsFor("got"))
        assertTrue(TouchTrace.wasFullyTyped("hone"))
        TouchTrace.forget(TouchTrace.Place.BAR)
        assertNull(TouchTrace.finishedPointsFor("got"), "closed")
        assertFalse(TouchTrace.wasFullyTyped("hone"))
    }
}
