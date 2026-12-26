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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * When a word is revised one word back (keyboards project, phase 6): [RevisionTracker], the bookkeeping
 * `KeyboardManager` and the development replay share, driven as the keyboard drives it.
 */
class RevisionTrackerTest {

    // "I just got hone from ": `hone` at 11, `from` at 16, and the revision `from`'s suggestions brought.
    private val home = WordRevision(typed = "hone", revised = "home", start = 11, between = " ", next = "from")
    private val never: (WordRevision) -> Boolean = { false }

    @Test
    fun aHyphenJoinsOnlyTheTwoPartsTypedInPlace() {
        val change = WordRevision("rmo", "rom", 2, "-", "com")
        fun finish(
            mark: Char = '-',
            first: Int = 2,
            next: Int = 6,
            firstTyped: Boolean = true,
            lastTyped: Boolean = true,
            interrupt: (RevisionTracker) -> Unit = {},
        ): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded("rmo", "rmo", first, firstTyped, mark, null, never)
            interrupt(tracker)
            return tracker.wordEnded("com", "com", next, lastTyped, null, change, never)
        }
        assertSame(change, finish())
        assertSame(change, finish { it.leftBehind(5, 6, 6) })
        assertNull(finish(mark = '\''))
        assertNull(finish(first = -1))
        assertNull(finish(first = 1))
        assertNull(finish(next = 7))
        assertNull(finish(firstTyped = false))
        assertNull(finish(lastTyped = false))
        assertNull(finish { it.fieldChanged() })
        assertNull(finish { it.leftBehind(6, 4, 4) })
        assertNull(finish { it.leftBehind(6, 6, 7) })
        assertNull(finish { it.wordEnded("", "", 6, false, '-', null, never) })
        val edit = assertNotNull(revisionEdit("A rmo-com! ", change))
        assertEquals("! ", edit.tail)
        assertEquals("rmo-com", edit.typed)
        assertEquals("rom-com", edit.revised)
        assertTrue(change.wasUndone { typed, revised -> typed == edit.typed && revised == edit.revised })
        assertFalse(change.wasUndone { typed, revised -> typed == "rmo" && revised == "rom" })
        assertNull(revisionEdit("A rmo-com ", change, isNextPicked = true))
        assertNull(revisionEdit("A rmo-Com ", change))
        assertNull(revisionEdit("A rmo-con! ", change))
        assertNull(revisionEdit("A rmo com! ", change))
    }

    @Test
    fun checkTheOriginalLettersWhenTheHyphenChangedTheFirstPart() {
        val change = WordRevision("no", "non", 2, "-", "profit", correctedFrom = "nno")
        fun finish(
            typed: String,
            fromKeys: Boolean = true,
            undo: Boolean = false,
            to: Int = 4,
        ): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded(typed, "no", 2, false, '-', null, never, correctedFromKeys = fromKeys)
            // The editor reports "nno" shrinking to "no" before the hyphen appears.
            tracker.leftBehind(5, to, to)
            tracker.leftBehind(4, 5, 5)
            return tracker.wordEnded("profit", "profit", 5, true, null, change, { undo })
        }
        assertSame(change, finish("nno"))
        assertNull(finish("onn"))
        assertNull(finish("no"))
        assertNull(finish("nno", fromKeys = false))
        assertNull(finish("nno", undo = true))
        assertNull(finish("nno", to = 3))
    }

    @Test
    fun aPairRequiresAllThreeWordsTypedInPlace() {
        val change = WordRevision("id of", "I'd have", 8, " ", "known")
        fun finish(
            first: Int = 8, second: Int = 11, last: Int = 14, picked: Int = -1,
            middle: String = "of", undone: Boolean = false,
        ): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded("id", "id", first, picked != 0, null, null, never)
            tracker.wordEnded(middle, middle, second, picked != 1, null, null, never)
            return tracker.wordEnded("known", "known", last, picked != 2, null, change, { undone })
        }
        assertSame(change, finish())
        for (i in 0..2) assertNull(finish(picked = i))
        assertNull(finish(first = -1))
        assertNull(finish(first = 7))
        assertNull(finish(second = 12))
        assertNull(finish(last = 15))
        assertNull(finish(middle = "if"))
        assertNull(finish(undone = true))
    }

    @Test
    fun aSecondSpaceCanFinishOnlyTheSamePhraseWithAPeriod() {
        val edit = WordRevision("Their", "They're", 0, " ", "busy", onlyAtSentenceEnd = true)
        fun typed(undone: Boolean = false) = RevisionTracker().apply {
            wordEnded("Their", "Their", 0, true, null, null, never)
            assertNull(wordEnded("busy", "busy", 6, true, null, edit, { undone }))
            assertNull(takePending())
            wordEnded("", "", -1, false, null, null, never)
        }
        val same = typed()
        same.secondSpace(". ", 11)
        assertSame(edit, same.takePending())
        same.secondSpace(". ", 11)
        assertNull(same.takePending())
        for (other in listOf(", ", "\n", "/", " ")) {
            val tracker = typed()
            tracker.secondSpace(other, 11)
            assertNull(tracker.takePending())
        }
        for (tracker in listOf(
            typed(true), typed().apply { fieldChanged() }, typed().apply { fieldRefused() },
            typed().apply { leftBehind(11, 2, 2) },
            typed().apply { wordEnded("day", "day", 11, true, null, null, never) },
        )) {
            tracker.secondSpace(". ", 11)
            assertNull(tracker.takePending())
        }
        val moved = typed()
        moved.secondSpace(". ", 42)
        assertNull(moved.takePending())
    }

    @Test
    fun aSentenceOnlyRevisionNeedsTheMarkBothAtTheKeyAndInTheEditor() {
        val revision = WordRevision("Their", "They're", 0, " ", "busy", onlyAtSentenceEnd = true)
        fun finish(mark: Char?): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded("Their", "Their", 0, true, null, null, never)
            return tracker.wordEnded("busy", "busy", 6, true, mark, revision, never)
        }
        for (mark in ".!?") {
            assertSame(revision, finish(mark))
            val edit = assertNotNull(revisionEdit("Their busy$mark ", revision))
            assertEquals("They're", edit.revised)
            assertEquals(" busy$mark ", edit.tail)
        }
        for (mark in listOf(null, ' ', ',', ':', ';', '-', '\n', '\'')) {
            assertNull(finish(mark))
            assertNull(revisionEdit("Their busy" + (mark ?: ""), revision, isNextPicked = true))
        }
    }

    /** `hone` and then `from` typed and ended at Space; returns what the end of `from` allows. */
    private fun RevisionTracker.honeThenFrom(
        revision: WordRevision? = home,
        honeWritten: String = "hone",
        honeAsTyped: Boolean = true,
        fromEnding: Char? = null,
        isUndone: (WordRevision) -> Boolean = never,
    ): WordRevision? {
        wordEnded("hone", honeWritten, 11, honeAsTyped, null, null, never)
        return wordEnded("from", "from", 16, true, fromEnding, revision, isUndone)
    }

    @Test
    fun `a revision is made between two words that stood as typed`() {
        val tracker = RevisionTracker()
        assertSame(home, tracker.honeThenFrom())
        assertSame(home, tracker.takePending())
        assertNull(tracker.takePending(), "written once")
        // At a mark that ends words too.
        assertSame(home, RevisionTracker().honeThenFrom(fromEnding = ','))
    }

    @Test
    fun `no revision of a glided word or of one picked from the strip`() {
        // Both go around the end of a typed word, and the keyboard lets go of the word before them.
        val glided = RevisionTracker()
        glided.wordEnded("hone", "hone", 11, true, null, null, never)
        glided.letGo()
        assertNull(glided.wordEnded("from", "from", 16, true, null, home, never))
        // A word Space took a correction for, which comes through the strip's commit, did not stand as typed.
        assertNull(RevisionTracker().honeThenFrom(honeWritten = "home", honeAsTyped = false))
        // Nor did the word whose end brought the revision, when it was one.
        val picked = RevisionTracker()
        picked.wordEnded("hone", "hone", 11, true, null, null, never)
        assertNull(picked.wordEnded("from", "form", 16, false, null, home, never))
    }

    @Test
    fun `a next word with an apostrophe or a hyphen in it stood as typed too`() {
        // "I hope hone isn't": the keyboard knows the taps of `isn't` only from the apostrophe on.
        val isnt = WordRevision(typed = "hone", revised = "home", start = 7, between = " ", next = "isn't")
        fun ends(vararg parts: Pair<String, Boolean>, last: Boolean = false): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded("hone", "hone", 7, true, null, null, never)
            for ((part, asTyped) in parts) assertNull(tracker.wordEnded(part, part, 12, asTyped, '\'', isnt, never))
            return tracker.wordEnded("isn't", "isn't", 12, last, null, isnt, never)
        }
        assertSame(isnt, ends("isn" to true))
        // Not where its beginning was picked, or is another word's.
        assertNull(ends("isn" to false))
        assertNull(ends("is" to true))
        assertNull(ends())
    }

    @Test
    fun `a next word that Space corrected counts as what it was corrected to`() {
        // "I just got hone fron ": both words have a slip, and the revision was judged by "from".
        val tracker = RevisionTracker()
        tracker.wordEnded("hone", "hone", 11, true, null, null, never)
        assertSame(home, tracker.wordEnded("fron", "from", 16, false, null, home, never))
        // Not where Space wrote something else than the revision was judged by, or left the word as it was after all.
        for ((written, asTyped) in listOf("front" to false, "fron" to true, "fron" to false)) {
            val other = RevisionTracker()
            other.wordEnded("hone", "hone", 11, true, null, null, never)
            assertNull(other.wordEnded("fron", written, 16, asTyped, null, home, never), written)
        }
        // The corrected word is no word to revise itself.
        val next = WordRevision(typed = "from", revised = "form", start = 16, between = " ", next = "work")
        assertNull(tracker.wordEnded("work", "work", 21, true, null, next, never))
    }

    @Test
    fun `no revision across a change of field, and the field's refusal ends with it`() {
        val tracker = RevisionTracker()
        tracker.wordEnded("hone", "hone", 11, true, null, null, never)
        tracker.fieldChanged()
        assertNull(tracker.wordEnded("from", "from", 16, true, null, home, never))
        // A field that did not take a revision as sent gets none again, until the keyboard starts on another.
        val refusing = RevisionTracker()
        refusing.fieldRefused()
        assertTrue(refusing.refused)
        assertNull(refusing.honeThenFrom())
        refusing.fieldChanged()
        assertFalse(refusing.refused)
        assertSame(home, refusing.honeThenFrom())
    }

    @Test
    fun `a cursor moved back in front of the word lets it go, and one that stays does not`() {
        val tracker = RevisionTracker()
        tracker.wordEnded("hone", "hone", 11, true, null, null, never)
        tracker.leftBehind(oldStart = 16, newStart = 4, newEnd = 4)
        assertNull(tracker.wordEnded("from", "from", 16, true, null, home, never))
        // The keyboard's own write moves the cursor on, and a selection opened elsewhere further on is no move back.
        val staying = RevisionTracker()
        staying.wordEnded("hone", "hone", 11, true, null, null, never)
        staying.leftBehind(oldStart = 15, newStart = 16, newEnd = 16)
        assertSame(home, staying.wordEnded("from", "from", 16, true, null, home, never))
        // A selection opened over the word is.
        val selecting = RevisionTracker()
        selecting.wordEnded("hone", "hone", 11, true, null, null, never)
        selecting.leftBehind(oldStart = 16, newStart = 11, newEnd = 15)
        assertNull(selecting.wordEnded("from", "from", 16, true, null, home, never))
    }

    @Test
    fun `after an apostrophe or a hyphen the word goes on`() {
        // `hone'` may become `hone's`: the word is not kept, and the next word has nothing to revise.
        val apostrophe = RevisionTracker()
        assertNull(apostrophe.wordEnded("hone", "hone", 11, true, '\'', null, never))
        assertNull(apostrophe.lastFinished)
        // `from-` may become `from-scratch`: nothing is revised yet, and `hone` is still the word finished last.
        val hyphen = RevisionTracker()
        assertNull(hyphen.honeThenFrom(fromEnding = '-'))
        assertEquals("hone", hyphen.lastFinished?.text)
    }

    @Test
    fun `a restored correction is no word to revise`() {
        // `teh` corrected to `the` at Space, then put back by the backspace: it never stood as typed, and the field's
        // word is not the one kept either.
        val tracker = RevisionTracker()
        tracker.wordEnded("teh", "the", 11, false, null, null, never)
        val teh = WordRevision(typed = "teh", revised = "tea", start = 11, between = " ", next = "from")
        assertNull(tracker.wordEnded("from", "from", 15, true, null, teh, never))
    }

    @Test
    fun `the word after a revision that changed its length moves with it`() {
        // "I can't wit until tomorrow": `wit` at 8 becomes `wait`, so `until` starts at 13, not 12.
        val wait = WordRevision(typed = "wit", revised = "wait", start = 8, between = " ", next = "until")
        val tracker = RevisionTracker()
        tracker.wordEnded("wit", "wit", 8, true, null, null, never)
        assertSame(wait, tracker.wordEnded("until", "until", 12, true, null, wait, never))
        tracker.takePending()
        val edit = assertNotNull(revisionEdit("I can't wit until ", wait))
        tracker.revisionWritten(edit, wait.start)
        assertEquals(13, tracker.lastFinished?.start)
        // A revision of `until` is judged at its new place, and refused at the old one.
        val at13 = WordRevision(typed = "until", revised = "unto", start = 13, between = " ", next = "now")
        assertSame(at13, RevisionTracker().apply {
            wordEnded("wit", "wit", 8, true, null, null, never)
            wordEnded("until", "until", 12, true, null, wait, never)
            takePending()
            revisionWritten(edit, wait.start)
        }.wordEnded("now", "now", 19, true, null, at13, never))
        val at12 = WordRevision(typed = "until", revised = "unto", start = 12, between = " ", next = "now")
        assertNull(tracker.wordEnded("now", "now", 19, true, null, at12, never))
        // What lies before the edit stays where it is; what lies at or after its end moves.
        assertEquals(5, RevisionTracker.shifted(5, editEnd = 11, delta = 1))
        assertEquals(12, RevisionTracker.shifted(11, editEnd = 11, delta = 1))
        assertEquals(-1, RevisionTracker.shifted(-1, editEnd = 11, delta = 1))
    }

    // "Were all gping": `Were` at 0, `all` at 5, and what `going`, two words on, tells about it.
    private val were = WordRevision(typed = "Were", revised = "We're", start = 0, between = " all ", next = "going")

    private fun RevisionTracker.wereAll(wereAsTyped: Boolean = true, all: String = "all") {
        wordEnded("Were", "Were", 0, wereAsTyped, null, null, never)
        wordEnded(all, all, 5, true, null, null, never)
    }

    @Test
    fun `a word two back is revised where the one between left it open`() {
        val tracker = RevisionTracker().apply { wereAll() }
        assertSame(were, tracker.wordEnded("going", "going", 9, true, null, were, never))
        val edit = assertNotNull(revisionEdit("Were all going ", were))
        assertEquals(" all going ", edit.tail)
        tracker.revisionWritten(edit, were.start)
        assertEquals(10, tracker.lastFinished?.start)
        val written = assertNotNull(tracker.toRestore("We're all going ", 16, false, false), "offered back")
        tracker.takenBack(written)
        assertEquals(9, tracker.lastFinished?.start)
        // Not where it was picked, where another word stands between, or where the keyboard let go of it.
        val picked = RevisionTracker().apply { wereAll(wereAsTyped = false) }
        assertNull(picked.wordEnded("going", "going", 9, true, null, were, never))
        val other = RevisionTracker().apply { wereAll(all = "ill") }
        assertNull(other.wordEnded("going", "going", 9, true, null, were, never))
        val moved = RevisionTracker().apply {
            wereAll()
            leftBehind(oldStart = 9, newStart = 2, newEnd = 2)
        }
        assertNull(moved.wordEnded("going", "going", 9, true, null, were, never))
        val left = RevisionTracker().apply {
            wereAll()
            letGo()
        }
        assertNull(left.wordEnded("going", "going", 9, true, null, were, never))
    }

    @Test
    fun `a word two back stays revised when the last one is taken back`() {
        val tracker = RevisionTracker().apply { wereAll() }
        assertSame(were, tracker.wordEnded("gping", "going", 9, true, null, were, never))
        tracker.revisionWritten(assertNotNull(revisionEdit("Were all going ", were)), were.start)
        val going = AutoCorrection(
            inserted = "going", replaced = "gping", change = SilentChange.CORRECTION, start = 10,
        )
        tracker.lastTakenBack(going)
        assertNotNull(tracker.toRestore("We're all gping ", 16, false, false))
    }

    @Test
    fun `a revision the user took back is not made again`() {
        val undone: (WordRevision) -> Boolean = { it.typed == "hone" && it.revised == "home" }
        assertNull(RevisionTracker().honeThenFrom(isUndone = undone))
    }

    @Test
    fun `the strip offers a revision back until the next word begins, and the take-back moves the word after`() {
        val tracker = RevisionTracker()
        tracker.honeThenFrom()
        val revision = assertNotNull(tracker.takePending())
        val edit = assertNotNull(revisionEdit("I just got hone from ", revision))
        tracker.revisionWritten(edit, revision.start)
        val field = "I just got home from "
        val written =
            assertNotNull(tracker.toRestore(field, cursor = 21, isSelectionMode = false, isComposingWord = false))
        assertNull(tracker.toRestore(field, cursor = 21, isSelectionMode = false, isComposingWord = true), "a new word")
        assertNull(tracker.toRestore(field, cursor = 21, isSelectionMode = true, isComposingWord = false), "selected")
        assertNull(tracker.toRestore(field, cursor = 30, isSelectionMode = false, isComposingWord = false), "elsewhere")
        assertNull(tracker.toRestore("I just got hone from ", 21, false, false), "the field no longer holds it")
        assertSame(written, tracker.toRestore(field, cursor = -1, isSelectionMode = false, isComposingWord = false))
        tracker.takenBack(written)
        assertNull(tracker.written)
        assertEquals(16, tracker.lastFinished?.start)
        // And it is offered only until the next word ends.
        val next = RevisionTracker()
        next.honeThenFrom()
        next.takePending()
        next.revisionWritten(edit, revision.start)
        next.wordEnded("work", "work", 21, true, null, null, never)
        assertNull(next.written)
    }

    // ── The capital of a name's first word ───────────────────────────────────────────────────────────────────────

    // "to new york ": `new` at 3, `york` at 7.
    private val new = WordRevision(typed = "new", revised = "New", start = 3, between = " ", next = "york")

    /** `new` and then `york` typed, the last one now [written]. */
    private fun RevisionTracker.newThenYork(word: String, written: String, asTyped: Boolean): WordRevision? {
        wordEnded("new", "new", 3, true, null, null, never)
        return wordEnded(word, written, 7, asTyped, null, new, never)
    }

    @Test
    fun `the first word of a name gets its capital with the last one, and not without it`() {
        assertSame(new, RevisionTracker().newThenYork("york", "York", asTyped = false), "Space wrote the capital")
        assertSame(new, RevisionTracker().newThenYork("York", "York", asTyped = true), "typed with it")
        val corrected = RevisionTracker()
        corrected.wordEnded("nwe", "new", 3, false, null, null, never)
        assertSame(new, corrected.wordEnded("york", "York", 7, false, null, new, never), "the first one put right")
        assertNull(RevisionTracker().newThenYork("york", "york", asTyped = true), "taken back before")
        assertSame(new, RevisionTracker().newThenYork("yprk", "York", asTyped = false), "the last one put right")
        assertNull(RevisionTracker().newThenYork("Yprk", "Yprk", asTyped = true), "judged by what Space did not write")
        // A word picked from the strip counts as one that Space ended, and the capital comes with the last word too.
        assertSame(new, RevisionTracker().newThenYork("York", "York", asTyped = false), "the last one picked")
        val picked = RevisionTracker()
        picked.wordEnded("new", "new", -1, false, null, null, never)
        assertSame(new, picked.wordEnded("york", "York", 7, false, null, new, never), "the first one picked")
        // Any other revision still wants both words as typed, or this one as Space made it.
        val tracker = RevisionTracker()
        tracker.wordEnded("hone", "hone", 11, true, null, null, never)
        assertNull(tracker.wordEnded("from", "from", 16, false, null, home, never))
    }

    @Test
    fun `both capitals of a name are taken back at once`() {
        fun taken(typed: String, revised: String, tail: String, last: AutoCorrection): String? =
            RevisionTracker.Written(RevisionEdit(typed, revised, tail), 3).takeIf { it.goesWith(last) }
                ?.withLastTakenBack(last)?.edit?.let { it.typed + it.tail }
        val york = AutoCorrection(inserted = "York", replaced = "york", change = SilentChange.CAPITAL, start = 7)
        assertEquals("new york ", taken("new", "New", " York ", york))
        assertEquals("new york, ", taken("new", "New", " York, ", york))
        // In an editor that curls the apostrophe.
        val joes = york.copy(inserted = "Joe's", replaced = "joe's")
        assertEquals("trader joe's ", taken("trader", "Trader", " Joe’s ", joes))
        assertEquals("father’s day ", taken("father’s", "Father's", " Day ", york.copy("Day", "day")))
        val yprk = york.copy(replaced = "yprk", change = SilentChange.CORRECTION)
        assertEquals("new yprk ", taken("new", "New", " York ", yprk), "a word that was wrong as well")
        assertNull(taken("hone", "home", " York ", york), "a slip")
        assertNull(taken("new", "New", " City ", york), "another word")
    }

    @Test
    fun `a slip put right with the word behind it is offered back once that one was taken back`() {
        val tracker = RevisionTracker()
        tracker.wordEnded("hone", "hone", 11, asTyped = true, null, null, never)
        tracker.wordEnded("frpm", "from", 16, asTyped = false, null, home, never)
        assertSame(home, tracker.takePending())
        tracker.revisionWritten(RevisionEdit("hone", "home", " from "), 11)
        val from = AutoCorrection(inserted = "from", replaced = "frpm", change = SilentChange.CORRECTION, start = 16)
        assertFalse(assertNotNull(tracker.written).goesWith(from), "each is taken back by itself")

        fun offered(text: String) =
            tracker.toRestore(text, text.length, isSelectionMode = false, isComposingWord = false)?.edit
        assertEquals("hone", offered("I just got home from ")?.typed)
        tracker.lastTakenBack(from)
        assertNull(offered("I just got home from "), "as the text was before")
        val edit = assertNotNull(offered("I just got home frpm "))
        assertEquals("hone frpm ", edit.typed + edit.tail)
        tracker.lastTakenBack(from.copy(inserted = "form"))
        assertNull(tracker.written, "not the word that stands there")
    }

    @Test
    fun `restore only the exact original of an automatic edit at this position`() {
        val restore = WordRevision("right", "tight", 4, " ", "corner", correctedFrom = "tight")
        fun run(typed: String, auto: Boolean, at: Int = 4, picked: Boolean = false): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded(typed, "right", at, !auto, null, null, never, correctedFromKeys = auto)
            return tracker.wordEnded("corner", "corner", 10, !picked, null, restore, never)
        }
        assertSame(restore, run("tight", true))
        assertNull(run("right", false))
        assertNull(run("tight", false))
        assertNull(run("tight", true, 5))
        assertNull(run("tight", true, picked = true))
        assertNull(run("rigjt", true))
    }

    @Test
    fun `the third word never removes an apostrophe the user typed or picked`() {
        for (asTyped in listOf(true, false)) {
            val tracker = RevisionTracker()
            val undo = WordRevision("We'll", "Well", 0, " have ", "you", correctedFrom = "Well")
            tracker.wordEnded("We'll", "We'll", 0, asTyped, null, null, never)
            tracker.wordEnded("have", "have", 6, true, null, null, never)
            assertNull(tracker.wordEnded("you", "you", 11, true, null, undo, never))
        }
    }

    @Test
    fun `a third word can disprove an apostrophe the keyboard added`() {
        val tracker = RevisionTracker()
        val first = WordRevision("Your", "You're", 0, " ", "right")
        val restore = WordRevision("You're", "Your", 0, " right ", "shoe", correctedFrom = "Your")
        tracker.wordEnded("Your", "Your", 0, true, null, null, never)
        assertSame(first, tracker.wordEnded("right", "right", 5, true, null, first, never))
        tracker.revisionWritten(RevisionEdit("Your", "You're", " right "), 0)
        assertSame(restore, tracker.wordEnded("shoe", "shoe", 13, true, null, restore, never))
    }

    @Test
    fun aLaterContractionRequiresTheExactAutomaticEditAndTypedNeighbors() {
        val question = WordRevision("Wherever", "Where've", 0, " I ", "been", correctedFrom = "Whereve")
        fun check(
            first: String = "Whereve", automatic: Boolean = true, middle: String = "i", picked: Boolean = false,
            typedLast: Boolean = true, start: Int = 0,
        ): WordRevision? {
            val tracker = RevisionTracker()
            tracker.wordEnded(first, "Wherever", start, !automatic, null, null, never, correctedFromKeys = automatic)
            tracker.wordEnded(middle, middle, 9, !picked, null, null, never)
            return tracker.wordEnded("been", "been", 11, typedLast, null, question, never)
        }
        assertSame(question, check())
        assertSame(question, check(middle = "I"))
        assertNull(check(first = "Wherever", automatic = false))
        assertNull(check(first = "Wherevr"))
        assertNull(check(automatic = false))
        assertNull(check(start = 2))
        assertNull(check(middle = "you"))
        assertNull(check(picked = true))
        assertNull(check(typedLast = false))
    }
}
