package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldAutoCorrection
import dev.patrickgold.florisboard.dictate.field.FieldText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FieldCorrectionTest {
    /** What Space makes of [field], and that the backspace right after leads back to it. */
    private fun corrected(field: FieldText, word: String, corrected: String): FieldText {
        val correction = checkNotNull(fieldCorrection(field, word, corrected))
        assertEquals(FieldAutoCorrection(field.cursor - word.length, word, corrected), correction)
        val after = field.replaceAnswered(word, corrected)
        assertEquals(field, correction.undo(after))
        return after
    }

    @Test
    fun `the word at the cursor is corrected, and the backspace after puts it back`() {
        assertEquals(FieldText("Where is the "), corrected(FieldText("Where is teh"), "teh", "the"))
        assertEquals(FieldText("Thanks a lot "), corrected(FieldText("Thanks alot"), "alot", "a lot"))
        // Before a space that stands already, the cursor goes behind it.
        assertEquals(FieldText("in the end", cursor = 7), FieldText("in teh end", cursor = 6).replaceAnswered("teh", "the"))
    }

    @Test
    fun `only the part of a word the strip answers is written over`() {
        assertEquals(FieldText("It is well-known "), corrected(FieldText("It is well-knwon"), "knwon", "known"))
        // The same for a tap on the strip, and for one that takes the colon of an emoji search with it.
        assertEquals(FieldText("It is well-known "), FieldText("It is well-kno").replaceAnswered("kno", "known"))
        assertEquals(FieldText("Hi \uD83D\uDE42 "), FieldText("Hi :smi").replaceAnswered(":smi", "\uD83D\uDE42"))
    }

    @Test
    fun `a tap inside a word or between two is the field's own replacement`() {
        for (field in listOf(FieldText("Ich komm", cursor = 6), FieldText("Ich "), FieldText("hallo, du", cursor = 5))) {
            assertEquals(field.replaceWord("komme"), field.replaceAnswered("", "komme"))
        }
        val inside = FieldText("tehran", cursor = 3)
        assertEquals(inside.replaceWord("the"), inside.replaceAnswered("teh", "the"))
        // An answer to what stood there before.
        assertEquals(FieldText("then "), FieldText("tehn").replaceAnswered("teh", "then"))
    }

    @Test
    fun `Space corrects nothing between words, inside one, over marked text or into itself`() {
        assertNull(fieldCorrection(FieldText("teh "), "", "the"))
        assertNull(fieldCorrection(FieldText("teh "), "teh", "the"))
        assertNull(fieldCorrection(FieldText("tehran", cursor = 3), "teh", "the"))
        assertNull(fieldCorrection(FieldText("teh", cursor = 3, selection = 0..3), "teh", "the"))
        assertNull(fieldCorrection(FieldText("the"), "the", "the"))
    }
}
