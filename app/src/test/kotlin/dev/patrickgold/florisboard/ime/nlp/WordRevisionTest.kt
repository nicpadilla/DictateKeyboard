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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The edits a revision one word back makes in the field (keyboards project, phase 6), on a plain string standing in
 * for the editor: what `KeyboardManager` writes, checks and takes back.
 */
class WordRevisionTest {

    /** "hone" revised as worked out while "from" was typed after "I just got hone ", at offset 11. */
    private val hone = WordRevision(typed = "hone", revised = "home", start = 11, between = " ", next = "from")

    /** The field once [edit] is written: the characters before the cursor replaced, as the editor does it. */
    private fun write(text: String, deleteBefore: Int, insert: String) = text.dropLast(deleteBefore) + insert

    @Test
    fun aPairIsWrittenAndTakenBackTogether() {
        val revision = WordRevision("id of", "I'd have", 8, " ", "known")
        val field = "If only id of known! "
        val edit = assertNotNull(revisionEdit(field, revision))
        assertEquals(" known! ", edit.tail)
        val result = write(field, edit.deleteBefore, edit.revised + edit.tail)
        assertEquals("If only I'd have known! ", result)
        assertTrue(revisionStands(result, edit))
        assertEquals(field, write(result, edit.restoreDeleteBefore, edit.typed + edit.tail))
        assertNull(revisionEdit("If only ID of known! ", revision))
        assertNull(revisionEdit("If only id if known! ", revision))
        assertNull(revisionEdit("If only id of known", revision))
    }

    @Test
    fun `the revised word is written in place and the rest of the field stays as it was`() {
        val field = "I just got hone from "
        val edit = assertNotNull(revisionEdit(field, hone))
        assertEquals(" from ", edit.tail)
        assertEquals("I just got home from ", write(field, edit.deleteBefore, edit.revised + edit.tail))
    }

    @Test
    fun `a restore chip after a revision brings back the typed word`() {
        val field = "I just got hone from "
        val edit = assertNotNull(revisionEdit(field, hone))
        val revised = write(field, edit.deleteBefore, edit.revised + edit.tail)
        // The chip is offered while the revision stands right before the cursor…
        assertTrue(revisionStands(revised, edit))
        // …and a tap on it writes the typed word back, nothing else.
        assertEquals(field, write(revised, edit.restoreDeleteBefore, edit.typed + edit.tail))
        // Once the next word has begun, there is no chip.
        assertFalse(revisionStands(revised + "w", edit))
    }

    @Test
    fun `an apostrophe put back lengthens the word, and the chip takes it back`() {
        // The apostrophe pairs (keyboards project): "Hello, were going" once "going" has ended.
        val were = WordRevision(typed = "were", revised = "we're", start = 7, between = " ", next = "going")
        val field = "Hello, were going "
        val edit = assertNotNull(revisionEdit(field, were))
        val revised = write(field, edit.deleteBefore, edit.revised + edit.tail)
        assertEquals("Hello, we're going ", revised)
        assertTrue(revisionStands(revised, edit))
        assertEquals(field, write(revised, edit.restoreDeleteBefore, edit.typed + edit.tail))
        // At the field's start, with the keyboard's capital.
        val start = WordRevision(typed = "Were", revised = "We're", start = 0, between = " ", next = "heading")
        val atStart = assertNotNull(revisionEdit("Were heading. ", start))
        assertEquals("We're heading. ", write("Were heading. ", atStart.deleteBefore, atStart.revised + atStart.tail))
    }

    @Test
    fun enterRequiresTheLineBreakAtTheExpectedCursor() {
        val line = "I just got hone from\n"
        assertTrue(hone.endedAtLineBreak(line, line.length))
        assertFalse(hone.endedAtLineBreak(line.dropLast(1), line.length))
        assertFalse(hone.endedAtLineBreak("", 0))
        assertFalse(hone.endedAtLineBreak(line, -1))
        assertFalse(hone.endedAtLineBreak(line, line.length - 1))
        assertFalse(hone.endedAtLineBreak(line + "\n", line.length + 1))
        assertFalse(WordRevision("hone", "home", -1, " ", "from").endedAtLineBreak(line, 9))
        val edit = assertNotNull(revisionEdit(line, hone))
        assertEquals(" from\n", edit.tail)
        val changed = write(line, edit.deleteBefore, edit.revised + edit.tail)
        assertEquals("I just got home from\n", changed)
        assertTrue(revisionStands(changed, edit))
        assertFalse(revisionStands(changed + "N", edit))
        assertEquals(line, write(changed, edit.restoreDeleteBefore, edit.typed + edit.tail))
    }

    @Test
    fun `a mark or a capital written at the next word's end does not stop the revision`() {
        val marked = assertNotNull(revisionEdit("I just got hone from. ", hone))
        assertEquals(" from. ", marked.tail)
        val capital = WordRevision(typed = "jog", revised = "job", start = 16, between = " ", next = "i")
        assertEquals(" I ", assertNotNull(revisionEdit("I love the new jog I ", capital)).tail)
    }

    @Test
    fun `an apostrophe the editor has curled is the same text, and stays as it is`() {
        val name = WordRevision(typed = "mother's", revised = "Mother's", start = 3, between = " ", next = "day")
        val edit = assertNotNull(revisionEdit("on mother’s Day ", name))
        assertEquals("mother’s", edit.typed)
        assertTrue(edit.isCapitalAlone)
        assertTrue(revisionStands("on Mother’s Day ", edit), "curled again as it was written")
        val were = WordRevision(typed = "were", revised = "we're", start = 0, between = " ", next = "don't")
        assertEquals(" don’t ", assertNotNull(revisionEdit("were don’t ", were)).tail)
    }

    @Test
    fun `a next word picked in the middle of a text has ended`() {
        val name = WordRevision(typed = "new", revised = "New", start = 8, between = " ", next = "York")
        // "new " typed into "we like now", and York picked: no space is written in front of the one that stands there.
        val edit = assertNotNull(revisionEdit("we like new York", name, isNextPicked = true))
        assertEquals(" York", edit.tail)
        assertTrue(revisionStands("we like New York", edit))
        assertNull(revisionEdit("we like new Yorker", name, isNextPicked = true), "another word stands there")
    }

    @Test
    fun `no revision of a text that no longer reads as it was judged`() {
        assertNull(revisionEdit("I just got bone from ", hone), "the typed word changed")
        assertNull(revisionEdit("I just got hone frog ", hone), "the next word changed")
        assertNull(revisionEdit("I just got hone from", hone), "the next word has not ended")
        assertNull(revisionEdit("I just got hone  from ", hone), "something else stands between the words")
        assertNull(revisionEdit("I just got phone from ", hone), "the typed word is part of another")
        assertNull(revisionEdit("I just got hone from now ", hone), "a word was typed after the next one")
    }

    @Test
    fun `a spelling fix that reveals a name changes and restores the whole name in one edit`() {
        val revision = WordRevision("ner", "New", 5, " ", "jersey", capitalizedNext = "Jersey")
        val before = "From ner jersey, "
        val edit = assertNotNull(revisionEdit(before, revision))
        val after = write(before, edit.deleteBefore, edit.revised + edit.tail)
        assertEquals("From New Jersey, ", after)
        assertEquals(before, write(after, edit.restoreDeleteBefore, edit.typed + edit.tail))
        assertNull(revisionEdit("From ner JERSEY ", revision))
        assertNull(revisionEdit("From ner shirt ", revision))
    }

    @Test
    fun joinAndUndoKeepPunctuationAndRequireBothOriginalFragments() {
        val join = WordRevision("bec", "because", 2, " ", "ause", joinsNext = true)
        val field = "a bec ause, "
        val edit = assertNotNull(revisionEdit(field, join))
        val revised = write(field, edit.deleteBefore, edit.revised + edit.tail)
        assertEquals("a because, ", revised)
        assertEquals(field, write(revised, edit.restoreDeleteBefore, edit.typed + edit.tail))
        assertNull(revisionEdit("a bec Ause, ", join))
        assertNull(revisionEdit("a bec  ause, ", join))
        assertNull(revisionEdit(field, join, isNextPicked = true))
        fun allowed(first: Boolean, second: Boolean, undone: Boolean = false): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded("bec", "bec", 2, first, null, null, { false })
            return tracker.wordEnded("ause", "ause", 6, second, null, join, { undone })
        }
        assertEquals(join, allowed(true, true))
        assertNull(allowed(false, true))
        assertNull(allowed(true, false))
        assertNull(allowed(true, true, undone = true))
    }
}
