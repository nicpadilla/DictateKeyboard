package dev.patrickgold.florisboard.ime.nlp.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EnglishTypingCorrectionsTest {
    @Test
    fun `frequent typos and missing apostrophes have a clear correction`() {
        for ((typed, expected) in mapOf(
            "teh" to "the", "Thsi" to "This", "recieve" to "receive",
            "dont" to "don't", "Youre" to "You're", "doesnt" to "doesn't",
            "im" to "I'm", "ive" to "I've", "couldnt" to "couldn't",
        )) {
            assertEquals(expected, EnglishTypingCorrections.correctionFor(typed, "en", true), typed)
        }
    }

    @Test
    fun `ambiguous words and intentional casing are not silently rewritten`() {
        for (word in listOf(
            "its", "were", "well", "ill", "hell", "shell", "shed", "wed", "cant", "wont", "lets",
            "form", "from", "IM", "IVE", "TEH", "iPhone", "tEh", "Samsung", "don't", "teh123",
        )) {
            assertNull(EnglishTypingCorrections.correctionFor(word, "en", true), word)
        }
    }

    @Test
    fun `English corrections do not change other languages`() {
        for (language in listOf("fr", "de", "id", "ms", "it", "pl")) {
            assertNull(EnglishTypingCorrections.correctionFor("im", language, true), language)
            assertNull(EnglishTypingCorrections.correctionFor("teh", language, true), language)
        }
    }

    @Test
    fun `turning off capitalization still permits spelling correction`() {
        assertEquals("i'm", EnglishTypingCorrections.correctionFor("im", "en", false))
        assertEquals("i've", EnglishTypingCorrections.correctionFor("ive", "EN", false))
        assertEquals("Don't", EnglishTypingCorrections.correctionFor("Dont", "en", false))
    }
}
