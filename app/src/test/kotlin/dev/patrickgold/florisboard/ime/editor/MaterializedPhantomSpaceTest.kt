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

import dev.patrickgold.florisboard.ime.nlp.PunctuationRule
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The space an accepted candidate promises, written at once instead of in front of the next word
 * (issue #393).
 *
 * The pair of rules has one job between them: the field must end up holding exactly the text it held
 * before, only a keystroke earlier. So they read the phantom space's own rule — what may stand in front
 * of a promised space, and what may stand behind one.
 */
class MaterializedPhantomSpaceTest {

    /** What the shipped `default` punctuation rule declares. */
    private val preceding = ".,;:?‽!&%)]}»©®™"
    private val following = "¿⸘¡([{"

    private fun materializes(
        candidate: String,
        textAfter: String = "",
        supportsAutoSpace: Boolean = true,
    ) = shouldMaterializePhantomSpace(
        candidate = candidate,
        textAfterCandidate = textAfter,
        supportsAutoSpace = supportsAutoSpace,
        symbolsPrecedingPhantomSpace = preceding,
    )

    private val rule = PunctuationRule(
        id = "default",
        symbolsPrecedingAutoSpace = "",
        symbolsFollowingAutoSpace = "",
        symbolsPrecedingPhantomSpace = preceding,
        symbolsFollowingPhantomSpace = following,
        symbolsTerminatingSentence = "",
    )

    private fun survives(next: String, textBefore: String = "hello ") =
        materializedSpaceSurvives(next, textBefore, rule)

    @Test
    fun `a picked word gets its space at once`() {
        assertTrue(materializes("hello"))
        assertTrue(materializes("top10"))
    }

    @Test
    fun `a candidate ending in a mark that takes a space after it gets one too`() {
        for (mark in preceding) {
            assertTrue(materializes("etc$mark"), "expected $mark to take a space after it")
        }
    }

    @Test
    fun `an emoji does not`() {
        // The phantom space never put one there either: nothing but a letter, a digit or one of the
        // opening marks below ever redeemed it, so an emoji followed by a word stayed tight.
        assertFalse(materializes("😄"))
    }

    @Test
    fun `a language that does not space its words gets nothing`() {
        // Chinese, Japanese: the phantom space refuses these outright, and a visible space would be a
        // typo rather than a preview of one.
        assertFalse(materializes("你好", supportsAutoSpace = false))
    }

    @Test
    fun `completing a word in the middle of a sentence does not double the space that is already there`() {
        assertFalse(materializes("hello", textAfter = " world"))
        assertFalse(materializes("hello", textAfter = "\nworld"))
    }

    @Test
    fun `completing a word at the end of the field does`() {
        assertTrue(materializes("hello", textAfter = ""))
    }

    @Test
    fun `completing a word right in front of a mark does not part the two`() {
        for (after in listOf(", world", "? Yes", ") and", "'s", "-book", "\u2764\uFE0F")) {
            assertFalse(materializes("hello", textAfter = after), after)
        }
    }

    @Test
    fun `completing a word right in front of another one does`() {
        assertTrue(materializes("hello", textAfter = "world"))
    }

    @Test
    fun `an empty candidate materializes nothing`() {
        assertFalse(materializes(""))
    }

    @Test
    fun `a word behind it keeps the space`() {
        assertTrue(survives("w"))
        assertTrue(survives("4"))
    }

    @Test
    fun `an opening mark keeps it`() {
        for (mark in following) {
            assertTrue(survives(mark.toString()), "expected $mark to keep the space")
        }
    }

    @Test
    fun `punctuation takes it back`() {
        for (mark in ".,;:?!)]}%'\u2019-\u2013/_\u2026\u201D\u00B0\u2122") {
            assertFalse(survives(mark.toString()), "expected $mark to take the space back")
        }
    }

    @Test
    fun `what is written apart from a word keeps it`() {
        // Lunch £12, see you ❤️, thanks @dana, salt & pepper, two + two: glued to the word before it.
        for (next in listOf("$", "£", "€", "#", "@", "&", "+", "=", "\u2764\uFE0F", "\uD83D\uDE00", "\uD83C\uDDEC")) {
            assertTrue(survives(next), "expected $next to keep the space")
        }
    }

    @Test
    fun `an address and code are written without it`() {
        assertFalse(survives("@gmail.com"), "the end of an address, written by one key")
        assertTrue(survives("@dana"))
        for (next in listOf("@", "#", "&", "+", "=", "~", "\"", "$", "/", ".")) {
            assertFalse(materializedSpaceSurvives(next, "jannis ", rule, maySpaceMarks = false), next)
        }
        for (next in listOf("w", "\uD83D\uDE00")) {
            assertTrue(materializedSpaceSurvives(next, "best ", rule, maySpaceMarks = false), "$next, as in any text")
        }
    }

    @Test
    fun `a quotation mark keeps it where it opens and takes it back where it closes`() {
        assertTrue(survives("\"", textBefore = "she said "))
        assertFalse(survives("\"", textBefore = "she said \"hello "))
        assertTrue(survives("\"", textBefore = "she said \"hello\" and "))
        assertTrue(survives("\"", textBefore = "a 5\" pipe\nshe said "))
        // Bold in a messenger.
        assertTrue(survives("*", textBefore = "this is "))
        assertFalse(survives("*", textBefore = "this is *very "))
    }

    @Test
    fun `a space takes it back, so the two never add up to a double space`() {
        assertFalse(survives(" "))
    }

    /** Enter writes its line break by this rule and takes nothing out before it ([EditorInstance.performEnter]). */
    @Test
    fun `a line break takes it back in any field`() {
        assertFalse(survives("\n", textBefore = "New York "))
        assertFalse(survives("\n", textBefore = "she said \"hello "))
        assertFalse(materializedSpaceSurvives("\n", "count ", rule, maySpaceMarks = false))
    }

    @Test
    fun `an empty commit has no opinion`() {
        // Deleting a selection commits `""`. It is not a character arriving behind the space and must
        // not be read as one.
        assertTrue(survives(""))
    }

    @Test
    fun `a field started anew is the same place where the cursor is the one the keyboard knows`() {
        val at = EditorRange.cursor(12)
        val before = EditorRange.cursor(9)
        assertTrue(startsInPlace(at, known = at, lastStart = before))
        assertFalse(startsInPlace(before, known = at, lastStart = before), "the cursor was put somewhere else")
        // York picked behind "new " writes twice, so the field starts twice, too fast to be read in between.
        assertTrue(startsInPlace(at, known = EditorRange.Unspecified, lastStart = at))
        assertFalse(startsInPlace(at, known = EditorRange.Unspecified, lastStart = before))
        assertFalse(startsInPlace(EditorRange.Unspecified, EditorRange.Unspecified, EditorRange.Unspecified))
    }

    @Test
    fun `the space stays the keyboard's own where the app starts the field anew`() {
        val promised = EditorInstance.PhantomSpaceState()
        promised.setActive(showComposingRegion = false, materialized = true)
        promised.fieldRestarted()
        assertTrue(promised.isActive && promised.isMaterialized)
        // The edit that wrote it is in the field already, so the next report is of something else.
        promised.setInactiveFromUpdate()
        assertFalse(promised.isActive || promised.isMaterialized)

        val behindMark = EditorInstance.AutoSpaceState()
        behindMark.fieldRestarted()
        assertFalse(behindMark.isActive)
        behindMark.setActive()
        behindMark.expectOneMoreUpdate()
        behindMark.fieldRestarted()
        assertTrue(behindMark.isActive)
        behindMark.setInactiveFromUpdate()
        assertFalse(behindMark.isActive)
    }
}
