package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.EditorInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a silent correction still stands right before the cursor, and what stands between ([AutoCorrection]). */
class AutoCorrectionTest {
    // "I saw teh" ended by something: `the` at 6, the cursor behind it at 9.
    private val the = AutoCorrection(inserted = "the", replaced = "teh", change = SilentChange.CORRECTION, start = 6)
    private val theWithSpace = the.copy(ending = ", ")

    private fun AutoCorrection.after(text: String, cursor: Int = text.length) = boundaryBefore(text, cursor)

    @Test
    fun undoRemembersTheCompoundAndReplacesJustTheLastPart() {
        val prefix = assertNotNull(CompoundPrefix.before("A day-to-dya", "dya"))
        assertEquals("day-to-", prefix.text)
        assertFalse(prefix.mayLearn)
        val change = AutoCorrection("day", "dya", SilentChange.CORRECTION, 9, compound = prefix)
        assertEquals("day-to-dya", change.typedForUndo)
        assertEquals("day-to-day", change.correctedForUndo)
        assertEquals(" ", change.after("A day-to-day "))
        assertEquals("dya", change.replaced)
        assertEquals("day", change.inserted)
    }

    @Test
    fun aPrefixMustBelongToThisWord() {
        assertEquals("R2-", CompoundPrefix.before("see R2-D2", "D2")?.text)
        for (text in listOf("dya", "a dya", "--dya", "a--dya", "-a-dya", "a-ady", "a-dya!", "z".repeat(46) + "-dya")) {
            assertNull(CompoundPrefix.before(text, "dya"), text)
        }
        assertNull(CompoundPrefix.before("a-", ""))
        assertNull(CompoundPrefix.before("a-day-to", "day-to"))
    }

    @Test
    fun `the word itself and the one character that ended it`() {
        assertEquals("", the.after("I saw the"))
        for (mark in " .,?!\n") assertEquals("$mark", the.after("I saw the$mark"), "$mark")
    }

    @Test
    fun `a mark and the space the keyboard wrote behind it`() {
        assertEquals(", ", theWithSpace.after("I saw the, "))
        assertEquals(",", theWithSpace.after("I saw the,"), "a second mark takes the space away again")
        assertEquals(" ", theWithSpace.after("I saw the "))
    }

    @Test
    fun `a space the user typed behind the mark is not part of it`() {
        assertNull(the.after("I saw the, "))
    }

    @Test
    fun `two characters that one key did not write are never part of it`() {
        for (ending in listOf(",,", "  ", "s ", "1 ", "\n ", ",\n", ". ")) {
            assertNull(theWithSpace.after("I saw the$ending"), "[$ending]")
        }
    }

    @Test
    fun `an emoji or several marks that ended the word`() {
        for (ending in listOf("\uD83D\uDE00", "\uD83D\uDC4D\uD83C\uDFFD", "!!", "...", "\u2764\uFE0F")) {
            val corrected = the.copy(ending = ending)
            assertEquals(ending, corrected.after("I saw the$ending"), ending)
            assertNull(corrected.after("I saw the$ending$ending"), "one more of them is another key")
            assertNull(corrected.after("I saw the$ending "), "and so is a space")
            assertNull(corrected.after("I saw the end of the$ending"), "the same word further along")
        }
    }

    @Test
    fun `in an editor that curls the apostrophe it is sent`() {
        val dont = AutoCorrection(inserted = "don't", replaced = "dont", change = SilentChange.CORRECTION, start = 2)
        for (ending in listOf("", " ", ",")) assertEquals(ending, dont.after("I don’t$ending"), "[$ending]")
        assertNull(dont.after("I dont "), "taken back already")
        assertNull(dont.after("I don“t "), "another mark")
    }

    @Test
    fun `only at its own place`() {
        assertNull(the.after("I saw the end of the "), "the same word further along")
        assertNull(theWithSpace.after("I saw the, the, "))
        assertNull(the.after("I saw teh "), "taken back already")
        assertNull(the.after("I saw "))
        assertNull(the.after(""))
    }

    @Test
    fun `without a place it is told by the text alone`() {
        assertEquals(" ", the.copy(start = -1).after("I saw the "))
        assertEquals(" ", the.after("saw the ", cursor = -1), "the cached text may begin anywhere")
        assertNull(the.copy(start = -1).after("I saw them "))
    }

    @Test
    fun `the space behind the mark of a corrected word is still the keyboard's once both edits are reported`() {
        val autoSpace = EditorInstance.AutoSpaceState()
        autoSpace.setActive()
        autoSpace.expectOneMoreUpdate() // the word was written at the same key as the mark
        repeat(2) { autoSpace.setInactiveFromUpdate() }
        assertTrue(autoSpace.isActive)
        autoSpace.setInactiveFromUpdate()
        assertFalse(autoSpace.isActive, "a report of something else ends it")
    }

    @Test
    fun `the typed word picked in the strip turns down what Space would have made of it`() {
        val turned = assertNotNull(turnedDown(picked = "wrok", typed = "wrok", marked = "work"))
        assertEquals("wrok" to "work", turned.replaced to turned.inserted)
        assertEquals(SilentChange.CORRECTION, turned.change)
        assertEquals(SilentChange.CAPITAL, turnedDown("nginx", "nginx", "Nginx")?.change)
    }

    @Test
    fun `any other pick turns nothing down`() {
        assertNull(turnedDown(picked = "work", typed = "wrok", marked = "work"), "the correction itself")
        assertNull(turnedDown(picked = "wok", typed = "wrok", marked = "work"), "another word")
        assertNull(turnedDown(picked = "wrok", typed = "wrok", marked = null), "Space would have left it")
        assertNull(turnedDown(picked = "work", typed = "work", marked = "work"))
        assertNull(turnedDown(picked = "Wrok", typed = "wrok", marked = "work"), "another spelling than the typed one")
    }
}
