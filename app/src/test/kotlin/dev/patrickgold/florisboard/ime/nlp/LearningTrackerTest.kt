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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * What the keyboard keeps to learn from the words it finishes (issue #318; keyboards project, phase 8): the pair a
 * typed word forms with the last one, held until the next word ends.
 */
class LearningTrackerTest {
    /**
     * [word] typed after [before] and ended with Space as the keyboard ends it: the word end, then the word as it
     * stood. Returns what the word before taught.
     */
    private fun LearningTracker.type(
        word: String,
        before: String,
        wasTyped: Boolean = true,
        revisingBefore: Boolean = false,
        mayLearn: Boolean = true,
        start: Int = before.length,
    ): LearningTracker.Kept? {
        val kept = wordEnded(word, start, before, revisingBefore)
        stood(word, before, wasTyped, mayLearn)
        return kept
    }

    @Test
    fun `a typed word's pair with the last one is learned once the next word ends with both standing`() {
        val tracker = LearningTracker()
        assertNull(tracker.type("Thank", ""))
        assertNull(tracker.type("you", "Thank ")?.pairBefore, "Thank began no pair")
        val you = assertNotNull(tracker.type("so", "Thank you "))
        assertEquals("you", you.word)
        assertEquals("Thank", you.pairBefore)
        // A word not typed from the keys, dictated or pasted, pairs with nothing, and the chain breaks at it.
        val pasted = tracker.stood("much", "Thank you so ", wasTyped = false, mayLearn = true)
        assertEquals(WordOrigin.OTHER, pasted?.origin)
        assertEquals(WordOrigin.TYPED, tracker.stood("so", "Thank you ", wasTyped = true, mayLearn = true)?.origin)
    }

    @Test
    fun `a pasted word, another place or a correction pairs with nothing`() {
        val tracker = LearningTracker()
        tracker.type("see", "")
        tracker.type("you", "see ", wasTyped = false)
        assertNull(tracker.type("there", "see you ")?.pairBefore, "a pasted word closes no pair")
        assertNull(tracker.type("soon", "see you there ")?.pairBefore, "and begins none")
        // The text before must end in the last word: the cursor went elsewhere.
        tracker.type("great", "It is ")
        tracker.type("idea", "Another ")
        assertNull(tracker.type("now", "Another idea ")?.pairBefore)
        // Corrected at Space: the keyboard breaks the chain.
        tracker.type("teh", "")
        tracker.chainBroken()
        tracker.type("cat", "the ")
        assertNull(tracker.type("sat", "the cat ")?.pairBefore)
        // A Space after a mark ends no word, and ends the chain: "see, you".
        tracker.type("see", "")
        assertNull(tracker.stood("", "see, ", wasTyped = true, mayLearn = true))
        tracker.type("you", "see, ")
        assertNull(tracker.type("later", "see, you ")?.pairBefore)
    }

    @Test
    fun `a pair is not learned when its word is revised, deleted or changed before the next word ends`() {
        val tracker = LearningTracker()
        tracker.type("got", "I ")
        tracker.type("hone", "I got ")
        // Phase 6 revises `hone` to `home` once `from` ends: neither its pair nor one with `from` is learned.
        assertNull(tracker.type("from", "I got hone ", revisingBefore = true), "(got, hone) is not learned")
        assertNull(tracker.type("work", "I got home from ")?.pairBefore, "nor (hone, from)")
        tracker.type("a", "")
        tracker.type("whole", "a ")
        assertNull(tracker.type("lot", "a hole ")?.pairBefore, "the word was changed before the next one ended")
        tracker.type("a", "")
        tracker.type("whole", "a ")
        assertNull(tracker.type("lot", ""), "the words were deleted")
        // The word before the pair changed while the second word stood.
        tracker.type("got", "I ")
        tracker.type("home", "I got ")
        assertNull(tracker.type("late", "I get home ")?.pairBefore, "got became get")
    }

    @Test
    fun `a word that ended where nothing may be learned teaches nothing, even once learning is allowed again`() {
        val tracker = LearningTracker()
        tracker.type("My", "")
        tracker.type("dear", "My ")
        // Incognito switched on for one word, then off before the next word ends.
        val dear = tracker.type("secret", "My dear ", mayLearn = false)
        assertEquals("My", dear?.pairBefore, "the word before, typed where learning was allowed, is judged as ever")
        assertNull(tracker.type("plans", "My dear secret "), "no pair (dear, secret)")
        assertNull(tracker.type("today", "My dear secret plans "), "nor (secret, plans)")
        // A pick in incognito pairs with nothing, and begins no pair either.
        tracker.type("see", "")
        tracker.picked("you", start = 4, textBefore = "see ", previous = "see", mayLearn = false)
        assertNull(tracker.type("soon", "see you "), "nothing from the pick")
        assertNull(tracker.type("then", "see you soon ")?.pairBefore, "nor (you, soon)")
    }

    @Test
    fun `a pair is learned only where both words stand as they were typed`() {
        fun afterThankYou(before: String, start: Int = before.length): LearningTracker.Kept? {
            val tracker = LearningTracker()
            tracker.type("Thank", "")
            tracker.type("you", "Thank ")
            return tracker.type("so", before, start = start)
        }
        assertEquals("Thank", afterThankYou("Thank you ")?.pairBefore)
        assertEquals("Thank", afterThankYou("Thank you, ")?.pairBefore, "after a mark and a space as well")
        assertEquals("Thank", afterThankYou("THANK YOU ")?.pairBefore, "in other capitals")
        assertNull(afterThankYou("Thank xyou "), "it no longer stands as a whole word")
        assertNull(afterThankYou("x Thank you ", start = 12), "the same words at another place")
        assertNull(afterThankYou("Thank you"), "no space or mark between: still one word")
        assertNull(afterThankYou("Thank, you "), "a mark went in between the two")
    }

    @Test
    fun `a field sent lets its last word teach, as it stands as sent`() {
        val tracker = LearningTracker()
        tracker.type("see", "")
        tracker.type("you", "see ")
        tracker.type("soon", "see you ")
        val soon = assertNotNull(tracker.sent("see you soon "), "sent after a Space")
        assertEquals("soon", soon.word)
        assertEquals("you", soon.pairBefore)
        assertNull(tracker.sent("see you soon "), "once")
        // Sent right after the word, or after a mark.
        tracker.type("bye", "")
        tracker.type("now", "bye ")
        assertEquals("bye", tracker.sent("bye now")?.pairBefore)
        tracker.type("many", "")
        tracker.type("thanks", "many ")
        assertEquals("thanks", tracker.sent("many thanks!")?.word)
        // Not a word changed or deleted before the send, nor one ended where nothing may be learned.
        tracker.type("got", "I ")
        tracker.type("hone", "I got ")
        assertNull(tracker.sent("I got home "))
        tracker.type("home", "I got ")
        assertNull(tracker.sent("I got "))
        tracker.type("my", "")
        tracker.type("secret", "my ", mayLearn = false)
        assertNull(tracker.sent("my secret "))
    }

    @Test
    fun `a pick ends the word before, holds its own pair, and a new field lets go`() {
        val tracker = LearningTracker()
        tracker.type("I", "")
        tracker.type("see", "I ")
        assertEquals("I", tracker.picked("you", 6, "I see ", previous = "see", mayLearn = true)?.pairBefore)
        assertEquals("see", tracker.type("soon", "I see you ")?.pairBefore)
        assertEquals("you", tracker.type("again", "I see you soon ")?.pairBefore, "and the next word pairs with it")
        tracker.letGo()
        assertNull(tracker.type("bye", "I see you soon again "))
    }

    @Test
    fun `a pair cannot span two lines even after indentation or a pick`() {
        for (gap in listOf("\n", "\n  ", "\r\n\t ", "\r ")) {
            val tracker = LearningTracker()
            tracker.type("call", "")
            tracker.type("later", "call$gap")
            assertNull(tracker.sent("call${gap}later "), gap)
            tracker.type("call", "")
            tracker.picked("later", 4 + gap.length, "call$gap", previous = "call", mayLearn = true)
            assertNull(tracker.sent("call${gap}later "), gap)
        }
    }

    @Test
    fun `a new field with the same last word cannot inherit a pair`() {
        val tracker = LearningTracker()
        tracker.type("call", "")
        tracker.letGo()
        tracker.type("somebody", "call ")
        assertNull(tracker.sent("call somebody "))
        tracker.type("tomorrow", "somebody ")
        assertNull(tracker.sent("somebody tomorrow "))
    }

    @Test
    fun `a pick after a word that was not typed pairs with nothing`() {
        val tracker = LearningTracker()
        // "Call the clinic" was dictated or pasted: the keyboard never saw `clinic` typed.
        tracker.picked("tomorrow", 16, "Call the clinic ", previous = "clinic", mayLearn = true)
        assertNull(tracker.type("early", "Call the clinic tomorrow "), "no pair (clinic, tomorrow)")
        assertEquals("tomorrow", tracker.type("then", "Call the clinic tomorrow early ")?.pairBefore, "the pick itself counts")
    }
}
