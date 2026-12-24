package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.input.InputShiftState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UnusedShiftTest {
    private fun contentAt(cursor: Int) = EditorContent.selectionOnly(EditorRange.cursor(cursor))

    /** "Nigerian Prince" became "Nigerian prince" in a web page that reported the space after Shift was pressed. */
    @Test
    fun `a Shift pressed by hand waits for its letter`() {
        assertTrue(isShiftUnused(InputShiftState.SHIFTED_MANUAL, EditorRange.cursor(11), contentAt(11)))
    }

    /** After "so. " Shift turns the capital off; the report of that space, come late, wrote "So. Cat" all the same. */
    @Test
    fun `a Shift pressed for a small letter at the start of a sentence waits too`() {
        assertTrue(isShiftUnused(InputShiftState.UNSHIFTED, EditorRange.cursor(4), contentAt(4)))
    }

    @Test
    fun `where none was pressed the shift follows the text`() {
        assertFalse(isShiftUnused(InputShiftState.UNSHIFTED, EditorRange.Unspecified, contentAt(4)))
        assertFalse(isShiftUnused(InputShiftState.UNSHIFTED, EditorRange.Unspecified, EditorContent.Unspecified))
    }

    @Test
    fun `a Shift pressed somewhere else does not`() {
        assertFalse(isShiftUnused(InputShiftState.SHIFTED_MANUAL, EditorRange.cursor(11), contentAt(12)))
        assertFalse(isShiftUnused(InputShiftState.SHIFTED_MANUAL, EditorRange.Unspecified, contentAt(0)))
    }

    @Test
    fun `the keyboard's own shift follows the text`() {
        for (state in listOf(InputShiftState.SHIFTED_AUTOMATIC, InputShiftState.CAPS_LOCK)) {
            assertFalse(isShiftUnused(state, EditorRange.cursor(11), contentAt(11)))
        }
    }

    /** In the bar "the Prince" became "the prince" when a translation was written into the app meanwhile. */
    @Test
    fun `a Shift pressed in one of the keyboard's own fields waits while that one reads the same`() {
        assertTrue(isShiftUnused(InputShiftState.SHIFTED_MANUAL, isAtSamePlace = true))
        assertFalse(isShiftUnused(InputShiftState.SHIFTED_MANUAL, isAtSamePlace = false))
        assertFalse(isShiftUnused(InputShiftState.SHIFTED_AUTOMATIC, isAtSamePlace = true))
    }
}
