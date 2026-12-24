package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasswordStripTest {
    /** Typing "I don't " into a password field used to bring up "know", "think" and "have". */
    @Test
    fun `nothing is suggested in a password field, whatever is switched on`() {
        for (isComposingEnabled in listOf(true, false)) {
            assertFalse(mayLookForSuggestions(KeyVariation.PASSWORD, isComposingEnabled, isSuggestionOn = true))
        }
    }

    @Test
    fun `every other field is as it was`() {
        for (variation in KeyVariation.entries - KeyVariation.PASSWORD) {
            assertTrue(mayLookForSuggestions(variation, isComposingEnabled = true, isSuggestionOn = false))
            assertTrue(mayLookForSuggestions(variation, isComposingEnabled = false, isSuggestionOn = true))
            assertFalse(mayLookForSuggestions(variation, isComposingEnabled = false, isSuggestionOn = false))
        }
    }
}
