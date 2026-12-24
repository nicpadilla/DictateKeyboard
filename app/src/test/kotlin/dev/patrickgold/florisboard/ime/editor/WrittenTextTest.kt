package dev.patrickgold.florisboard.ime.editor

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the keyboard wrote, found again in an editor that sets its own apostrophes ([readsAs]). */
class WrittenTextTest {
    @Test
    fun `an apostrophe may have been curled`() {
        assertTrue("don’t".readsAs("don't"))
        assertTrue("don't".readsAs("don’t"))
        assertTrue("the".readsAs("the"))
        assertFalse("don‘t".readsAs("don't"))
        assertFalse("dont".readsAs("don't"))
        assertFalse("Don’t".readsAs("don't"), "nothing else may differ")
    }

    @Test
    fun `at the end and at a place`() {
        assertTrue("I don’t ".endsAsWritten("don't "))
        assertFalse("I don’t ".endsAsWritten("don't"))
        assertFalse("n’t".endsAsWritten("don't"), "longer than the text")
        assertTrue("’t ".holdsAsWritten("'t"))
        assertTrue("I don’t".holdsAsWritten("don't", index = 2))
        assertFalse("I don’t".holdsAsWritten("don't", index = 3))
        assertFalse("I don’t".holdsAsWritten("don't", index = -1))
        assertTrue("I".holdsAsWritten("", index = 1))
    }
}
