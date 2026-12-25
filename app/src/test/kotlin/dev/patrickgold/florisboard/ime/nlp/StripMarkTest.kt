package dev.patrickgold.florisboard.ime.nlp

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When the strip marks the word a space will write ([isMarkedInStrip]). */
class StripMarkTest {
    private fun word(isTaken: Boolean, mayStillGrow: Boolean = false) =
        WordSuggestionCandidate("the", isEligibleForAutoCommit = isTaken, mayStillGrow = mayStillGrow)

    @Test
    fun `the word a space will write is marked at once`() {
        assertTrue(word(isTaken = true).isMarkedInStrip(paused = false))
        assertTrue(word(isTaken = true).isMarkedInStrip(paused = true))
    }

    @Test
    fun `where the letters may go on to another word it is marked once the typing pauses`() {
        assertFalse(word(isTaken = true, mayStillGrow = true).isMarkedInStrip(paused = false))
        assertTrue(word(isTaken = true, mayStillGrow = true).isMarkedInStrip(paused = true))
    }

    @Test
    fun `a word that is only offered is never marked`() {
        for (mayStillGrow in listOf(false, true)) for (paused in listOf(false, true)) {
            assertFalse(word(isTaken = false, mayStillGrow = mayStillGrow).isMarkedInStrip(paused))
        }
    }
}
