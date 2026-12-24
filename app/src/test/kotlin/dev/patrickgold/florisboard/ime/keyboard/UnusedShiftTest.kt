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

    @Test
    fun `a Shift pressed somewhere else does not`() {
        assertFalse(isShiftUnused(InputShiftState.SHIFTED_MANUAL, EditorRange.cursor(11), contentAt(12)))
        assertFalse(isShiftUnused(InputShiftState.SHIFTED_MANUAL, EditorRange.Unspecified, contentAt(0)))
    }

    @Test
    fun `the keyboard's own shift follows the text`() {
        for (state in InputShiftState.entries - InputShiftState.SHIFTED_MANUAL) {
            assertFalse(isShiftUnused(state, EditorRange.cursor(11), contentAt(11)))
        }
    }
}
