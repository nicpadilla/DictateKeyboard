package dev.patrickgold.florisboard.ime.editor

import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnterPolicyTest {
    private companion object {
        const val TEXT = InputType.TYPE_CLASS_TEXT
        const val LINES = TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        const val NO_ENTER_ACTION = EditorInfo.IME_FLAG_NO_ENTER_ACTION
        val OTHER_ACTIONS = listOf(
            EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_NEXT,
            EditorInfo.IME_ACTION_PREVIOUS,
        )
        val LEAVING_ACTIONS = listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO)
    }

    private fun breaks(type: Int, options: Int = 0, asksForBreak: Boolean = false, asKeyPress: Boolean = false): Boolean =
        enterOnlyBreaksLine(InputAttributes.wrap(type), ImeOptions.wrap(options), asksForBreak, asKeyPress)

    @Test
    fun `a note or a message field only breaks the line`() {
        assertTrue(breaks(LINES))
        assertTrue(breaks(LINES, EditorInfo.IME_ACTION_NONE))
        assertTrue(breaks(LINES or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, NO_ENTER_ACTION))
        // A send button beside a field where Enter breaks the line, the usual message field.
        for (action in OTHER_ACTIONS) assertTrue(breaks(LINES, action or NO_ENTER_ACTION), "action $action")
    }

    @Test
    fun `an Enter with an action of its own does not, unless the break is asked for`() {
        for (action in OTHER_ACTIONS) {
            assertFalse(breaks(LINES, action), "action $action")
            assertTrue(breaks(LINES, action, asksForBreak = true), "action $action")
        }
    }

    @Test
    fun `searching and going win over every flag`() {
        // The search bar of the Pixel launcher: several lines, no action on Enter, and searches all the same.
        for (action in LEAVING_ACTIONS) {
            for (flags in listOf(0, NO_ENTER_ACTION)) {
                for (asked in listOf(false, true)) assertFalse(breaks(LINES, action or flags, asked), "action $action")
            }
        }
    }

    @Test
    fun `a web page may send on a line break`() {
        val web = LINES or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        assertFalse(breaks(web))
        assertFalse(breaks(web, NO_ENTER_ACTION))
        assertFalse(breaks(web, asksForBreak = true))
        assertFalse(breaks(TEXT or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE))
    }

    @Test
    fun `one line, no text and an Enter pressed as a key are no line breaks`() {
        assertFalse(breaks(TEXT))
        assertFalse(breaks(TEXT, NO_ENTER_ACTION))
        assertFalse(breaks(InputType.TYPE_NULL))
        assertFalse(breaks(InputType.TYPE_CLASS_NUMBER))
        assertFalse(breaks(LINES, asKeyPress = true))
        assertFalse(breaks(LINES, NO_ENTER_ACTION, asKeyPress = true))
    }

    private val empty = { true }
    private val filled = { false }

    @Test
    fun `an app that empties its field at a line break has sent it`() {
        val sends = LineBreakSends()
        assertFalse(sends.sendsIn("chat"))
        sends.lineBroken("chat", now = 1_000)
        assertFalse(sends.sendsIn("chat"))
        sends.fieldChanged("chat", now = 1_040, empty)
        assertTrue(sends.sendsIn("chat"))
        assertFalse(sends.sendsIn("notes"))
        assertFalse(sends.sendsIn(null))
    }

    @Test
    fun `a report that comes before the field is emptied does not end the watch`() {
        val sends = LineBreakSends()
        sends.lineBroken("chat", now = 1_000)
        sends.fieldChanged("chat", now = 1_010, filled)
        sends.fieldChanged("chat", now = 1_300, empty)
        assertTrue(sends.sendsIn("chat"))
    }

    @Test
    fun `text that stays, another field, a later change and another key are no sending`() {
        fun LineBreakSends.broken() = apply { lineBroken("notes", now = 1_000) }
        val text = LineBreakSends().broken()
        text.fieldChanged("notes", now = 1_050, filled)
        assertFalse(text.sendsIn("notes"))

        val otherApp = LineBreakSends().broken()
        otherApp.fieldChanged("launcher", now = 1_050, empty)
        otherApp.fieldChanged("notes", now = 1_060, empty)
        assertFalse(otherApp.sendsIn("notes") || otherApp.sendsIn("launcher"))

        val later = LineBreakSends().broken()
        later.fieldChanged("notes", now = 2_500, empty)
        assertFalse(later.sendsIn("notes"))

        // The next line of a checklist is a new field, and empty; so is one emptied by the key after the break.
        val next = LineBreakSends().broken()
        next.movedOn()
        next.fieldChanged("notes", now = 1_050, empty)
        assertFalse(next.sendsIn("notes"))
    }

    @Test
    fun `the editor is asked only after a line break`() {
        var asked = 0
        val sends = LineBreakSends()
        val readsEmpty = { asked++; true }
        sends.fieldChanged("chat", now = 10, readsEmpty)
        sends.lineBroken(null, now = 20)
        sends.fieldChanged(null, now = 30, readsEmpty)
        assertEquals(0, asked)
        sends.lineBroken("chat", now = 40)
        sends.fieldChanged("chat", now = 50, readsEmpty)
        sends.fieldChanged("chat", now = 60, readsEmpty)
        assertEquals(1, asked)
    }

    @Test
    fun `Enter and Backspace lead from one line of a checklist to the next`() {
        val steps = LineSteps()
        steps.stepped("keep", now = 1_000)
        assertTrue(steps.mayLeadOn(now = 1_050))
        assertTrue(steps.mayLeadTo("keep", now = 1_200))
        assertFalse(steps.mayLeadTo("mail", now = 1_200), "another app")
        assertFalse(steps.mayLeadTo(null, now = 1_200))
        assertFalse(steps.mayLeadTo("keep", now = 3_000), "the user went there")
        assertFalse(steps.mayLeadOn(now = 3_000))
    }

    @Test
    fun `without such a key a new field is another text`() {
        assertFalse(LineSteps().mayLeadOn(now = 10))
        assertFalse(LineSteps().mayLeadTo(null, now = 10))
        val unnamed = LineSteps()
        unnamed.stepped(null, now = 1_000)
        assertFalse(unnamed.mayLeadTo(null, now = 1_010), "an app that gives no name cannot be told from another")
    }
}
