package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which words Enter may correct: those just typed, and none that got there another way ([mayCorrectAtEnter]). */
class EnterCorrectionTest {
    @BeforeTest
    @AfterTest
    fun reset() = TouchTrace.reset()

    private fun type(letters: String) {
        for (letter in letters) {
            TouchTrace.markPendingExact()
            TouchTrace.commit(letter.toString())
        }
    }

    @Test
    fun `a word just typed`() {
        type("mlik")
        assertTrue(mayCorrectAtEnter("mlik"))
        TouchTrace.pop()
        TouchTrace.pop()
        type("lk")
        assertTrue(mayCorrectAtEnter("mllk"), "a letter or two of it typed again")
    }

    @Test
    fun `not the last word of a dictation, whatever was typed before it`() {
        assertFalse(mayCorrectAtEnter("Rewe"))
        // Space ended the last typed word, whose taps are still kept.
        type("bei")
        TouchTrace.wordEnded()
        assertFalse(mayCorrectAtEnter("Rewe") || mayCorrectAtEnter("bei"))
        // Dictated right behind letters, which no Space has ended, and as long as they are.
        type("Rama")
        assertFalse(mayCorrectAtEnter("Rewe"))
    }

    @Test
    fun `not a pasted word, nor one begun by hand and finished by a paste`() {
        assertFalse(mayCorrectAtEnter("Takis"))
        type("Ta")
        assertFalse(mayCorrectAtEnter("Takis"))
    }

    @Test
    fun `not an old word tapped into, nor one only changed there`() {
        assertFalse(mayCorrectAtEnter("Kalle"))
        type("e")
        assertFalse(mayCorrectAtEnter("Kalle"))
    }

    @Test
    fun `not where no word ends`() {
        assertFalse(mayCorrectAtEnter(""))
    }
}
