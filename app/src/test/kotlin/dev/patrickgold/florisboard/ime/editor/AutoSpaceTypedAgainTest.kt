package dev.patrickgold.florisboard.ime.editor

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoSpaceTypedAgainTest {
    /** With "Auto-space after punctuation" on, "Yes. No" typed as everybody types it had two spaces in it. */
    @Test
    fun `the space the keyboard wrote behind a mark is not written twice`() {
        assertTrue(isAutoSpaceTypedAgain(" ", isAutoSpace = true, textBefore = ". "))
    }

    @Test
    fun `a space of the user's own is followed by as many as are typed`() {
        assertFalse(isAutoSpaceTypedAgain(" ", isAutoSpace = false, textBefore = ". "))
    }

    @Test
    fun `where the app took the space away it is written`() {
        assertFalse(isAutoSpaceTypedAgain(" ", isAutoSpace = true, textBefore = "."))
    }

    @Test
    fun `everything but a space goes the usual way`() {
        for (text in listOf("a", ",", "  ", "")) {
            assertFalse(isAutoSpaceTypedAgain(text, isAutoSpace = true, textBefore = ". "))
        }
    }
}
