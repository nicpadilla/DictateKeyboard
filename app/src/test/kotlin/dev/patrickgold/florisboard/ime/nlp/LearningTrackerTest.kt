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

import dev.patrickgold.florisboard.ime.nlp.latin.KeyProximityInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * What the keyboard keeps to learn from the words it finishes (issue #318; keyboards project, phase 8): the pair a
 * typed word forms with the last one, and the taps of a word the user kept, both held until the next word ends.
 */
class LearningTrackerTest {
    private val layout = KeyProximityInfo.Layout(intArrayOf('a'.code), floatArrayOf(0f), floatArrayOf(0f))

    private fun taps(word: String) = FloatArray(word.length * 2) { 0.1f }

    /** [word] ended at [start] after [before], as typed unless [asTyped] is false; what the word before taught. */
    private fun LearningTracker.end(
        word: String,
        before: String,
        start: Int = before.length,
        asTyped: Boolean = true,
        endingChar: Char? = null,
        revisingBefore: Boolean = false,
        mayLearn: Boolean = true,
    ) = wordEnded(word, start, before, asTyped, endingChar, taps(word), layout, revisingBefore, mayLearn)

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
    ): LearningTracker.Kept? {
        val kept = end(word, before, asTyped = wasTyped, revisingBefore = revisingBefore, mayLearn = mayLearn)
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
        tracker.type("Dear", "")
        // Incognito switched on for one word, then off before the next word ends.
        val dear = tracker.type("secret", "Dear ", mayLearn = false)
        assertEquals("Dear", dear?.word, "the word before, typed where learning was allowed, is judged as ever")
        assertNull(tracker.type("plans", "Dear secret "), "no taps, and no pair (Dear, secret)")
        assertNull(tracker.type("today", "Dear secret plans ")?.pairBefore, "nor (secret, plans)")
        // A pick in incognito pairs with nothing, and begins no pair either.
        tracker.type("see", "")
        tracker.picked("you", start = 4, textBefore = "see ", previous = "see", mayLearn = false)
        assertNull(tracker.type("soon", "see you "), "nothing from the pick")
        assertNull(tracker.type("then", "see you soon ")?.pairBefore, "nor (you, soon)")
    }

    @Test
    fun `the taps of a word count once the next word ends with it still standing as typed`() {
        val tracker = LearningTracker()
        assertNull(tracker.end("Thank", ""), "nothing waited before the first word")
        val kept = assertNotNull(tracker.end("you", "Thank ")?.taps)
        assertEquals("Thank", kept.word)
        assertEquals(0, kept.start)
        assertSame(layout, kept.layout)
        // After a mark and a space as well.
        tracker.end("much", "Thank you so ")
        assertEquals("much", tracker.end("See", "Thank you so much. ")?.taps?.word)
    }

    @Test
    fun `no taps count of a word deleted, changed, moved away from or about to be revised`() {
        val tracker = LearningTracker()
        tracker.end("hello", "")
        assertNull(tracker.end("there", "help "), "the word was changed before the next one ended")
        tracker.end("hello", "")
        assertNull(tracker.end("there", ""), "the word was deleted")
        tracker.end("hello", "")
        assertNull(tracker.end("there", "Ohello "), "it no longer stands as a whole word")
        tracker.end("hello", "")
        assertNull(tracker.end("there", "x hello ", start = 8), "the same word at another place")
        tracker.end("i", "")
        assertEquals("i", tracker.end("think", "I ")?.taps?.word, "a capital Space wrote is the same word")
        tracker.end("hone", "I got ")
        assertNull(tracker.end("from", "I got hone ", revisingBefore = true), "revised once this word ends")
        tracker.end("home", "")
        assertNull(tracker.end("again", "home", start = 4), "no space or mark between: still one word")
    }

    @Test
    fun `only a word that stood as typed and ended for good leaves taps to judge`() {
        val tracker = LearningTracker()
        tracker.end("teh", "", asTyped = false)
        assertNull(tracker.end("cat", "the "), "a corrected word leaves no taps")
        tracker.end("well", "", endingChar = '-')
        assertNull(tracker.end("known", "well-"), "a word may go on after a hyphen")
        tracker.end("well", "")
        // A Space after a mark ends no word, and leaves the word waiting.
        assertNull(tracker.wordEnded("", 6, "well, ", true, null, null, layout, false, mayLearn = true))
        assertEquals("well", tracker.end("then", "well, ")?.taps?.word)
        // No taps, a hardware keyboard, or no layout: nothing to keep.
        assertNull(tracker.wordEnded("one", 0, "", true, null, null, layout, false, mayLearn = true))
        assertNull(tracker.end("two", "one "))
        assertNull(tracker.wordEnded("one", 0, "", true, null, taps("one"), null, false, mayLearn = true))
        assertNull(tracker.end("two", "one "))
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
        assertNotNull(soon.taps)
        assertNull(tracker.sent("see you soon "), "once")
        // Sent right after the word, or after a mark.
        tracker.type("bye", "")
        tracker.end("now", "bye ")
        tracker.stood("now", "bye ", wasTyped = true, mayLearn = true)
        assertEquals("bye", tracker.sent("bye now")?.pairBefore)
        tracker.type("thanks", "")
        assertEquals("thanks", tracker.sent("thanks!")?.word)
        // Not a word changed or deleted before the send, nor one ended where nothing may be learned.
        tracker.type("got", "I ")
        tracker.type("hone", "I got ")
        assertNull(tracker.sent("I got home "))
        tracker.type("home", "I got ")
        assertNull(tracker.sent("I got "))
        tracker.type("secret", "", mayLearn = false)
        assertNull(tracker.sent("secret "))
    }

    @Test
    fun `a pick ends the word before, holds its own pair, and a new field lets go`() {
        val tracker = LearningTracker()
        tracker.type("see", "")
        assertEquals("see", tracker.picked("you", 4, "see ", previous = "see", mayLearn = true)?.taps?.word)
        val you = assertNotNull(tracker.type("soon", "see you "), "a picked word has no taps of its own, but a pair")
        assertNull(you.taps)
        assertEquals("see", you.pairBefore)
        assertEquals("you", tracker.type("again", "see you soon ")?.pairBefore, "and the next word pairs with it")
        tracker.type("bye", "")
        tracker.letGo()
        assertNull(tracker.type("now", "bye "))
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
