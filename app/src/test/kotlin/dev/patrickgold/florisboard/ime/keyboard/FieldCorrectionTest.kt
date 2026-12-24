package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldText
import kotlin.test.Test
import kotlin.test.assertEquals

class FieldCorrectionTest {
    @Test
    fun `only the part of a word the strip answers is written over`() {
        assertEquals(FieldText("Thanks a lot "), FieldText("Thanks alot").replaceAnswered("alot", "a lot"))
        assertEquals(FieldText("It is well-known "), FieldText("It is well-kno").replaceAnswered("kno", "known"))
        // The colon of an emoji search goes with it.
        assertEquals(FieldText("Hi \uD83D\uDE42 "), FieldText("Hi :smi").replaceAnswered(":smi", "\uD83D\uDE42"))
        // Before a space that stands already, the cursor goes behind it.
        assertEquals(FieldText("in the end", cursor = 7), FieldText("in teh end", cursor = 6).replaceAnswered("teh", "the"))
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
}
