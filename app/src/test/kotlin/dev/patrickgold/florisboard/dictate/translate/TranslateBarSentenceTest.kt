package dev.patrickgold.florisboard.dictate.translate

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranslateBarSentenceTest {
    private fun startsSentence(text: String) = TranslateBarController.startsSentence(text)

    @Test
    fun `a sentence starts with the text, behind a stop and on a new line`() {
        for (text in listOf("", " ", "No. ", "No? ", "No!  ", "No\u2026 ", "No... ", "no\n", "no,\n  ")) {
            assertTrue(startsSentence(text), "[$text]")
        }
        for (text in listOf("no", "no ", "no, ", "no.", "no: ")) assertFalse(startsSentence(text), "[$text]")
    }

    @Test
    fun `quotation marks and brackets around the space do not matter`() {
        for (text in listOf("\"", "(", "\"No.\" ", "No. \"", "(No.) ", "No. (")) {
            assertTrue(startsSentence(text), "[$text]")
        }
        for (text in listOf("he said \"", "no (", "\"no\" ", "no.\"")) assertFalse(startsSentence(text), "[$text]")
    }

    @Test
    fun `the stops of an abbreviation end no sentence`() {
        for (text in listOf("e.g. ", "in the U.S. ", "at 5 p.m. ")) assertFalse(startsSentence(text), "[$text]")
        assertTrue(startsSentence("in the U.S.! "))
        assertTrue(startsSentence("it costs 3.5. "))
    }
}
