package dev.patrickgold.florisboard.ime.nlp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The changes made in a field, found again when the cursor comes back to one ([RecentCorrections]), driven on a text
 * with a cursor as the keyboard drives it.
 */
class RecentCorrectionsTest {
    /** A text field and the keyboard on it: what is typed, corrected and taken back happens to both. */
    private class Field(var text: String = "", limit: Int = 20) {
        val recent = RecentCorrections(limit)
        var cursor = text.length
        var selectionEnd = cursor

        /** What the app or the user writes without the keyboard's doing anything about it. */
        fun type(typed: String) {
            text = text.replaceRange(cursor, selectionEnd, typed)
            at(cursor + typed.length)
        }

        fun at(position: Int) {
            cursor = position
            selectionEnd = position
        }

        /** The cursor right behind the [nth] place [word] stands at, from 1. */
        fun behind(word: String, nth: Int = 1) = at(placeOf(word, nth) + word.length)

        fun select(word: String) {
            cursor = placeOf(word)
            selectionEnd = cursor + word.length
        }

        private fun placeOf(word: String, nth: Int = 1): Int {
            var place = -1
            repeat(nth) { place = text.indexOf(word, place + 1).also { check(it >= 0) { "no $word in $text" } } }
            return place
        }

        /** [typed] ends at the cursor and becomes [corrected]. */
        fun correct(typed: String, corrected: String, ending: String = " ", isPlaceKnown: Boolean = true) {
            type(typed)
            val before = text.take(cursor - typed.length)
            val change = if (typed.equals(corrected, ignoreCase = true)) SilentChange.CAPITAL else SilentChange.CORRECTION
            recent.noted(
                AutoCorrection(corrected, typed, change, start = if (isPlaceKnown) before.length else -1),
                textBefore = before,
                atEndOfText = cursor == text.length,
            )
            text = before + corrected + text.drop(cursor)
            at(before.length + corrected.length)
            type(ending)
        }

        /** The word before the last one is revised once the last one has ended, as in "a while lot ". */
        fun revise(typed: String, revised: String) {
            val start = text.lastIndexOf(typed)
            text = text.replaceRange(start, start + typed.length, revised)
            at(cursor + revised.length - typed.length)
            recent.moved(start + typed.length, revised.length - typed.length)
            recent.noted(
                AutoCorrection(revised, typed, SilentChange.CORRECTION, start), text.take(start), atEndOfText = false,
            )
        }

        fun found(knowsPlace: Boolean = true): RecentCorrections.Found? = recent.find(
            textBefore = text.take(cursor),
            selected = text.substring(cursor, selectionEnd),
            textAfter = text.drop(selectionEnd),
            start = if (knowsPlace) cursor else -1,
        )

        /** The word the strip offers first. */
        fun offered(knowsPlace: Boolean = true): String? = found(knowsPlace)?.entry?.correction?.replaced

        /** The tap on it. */
        fun takeBack() {
            val found = assertNotNull(found())
            val correction = found.entry.correction
            if (!found.isSelected) {
                assertTrue(text.take(cursor).endsWith(correction.inserted.take(found.behindCursor)))
                assertTrue(text.drop(cursor).startsWith(correction.inserted.drop(found.behindCursor)))
                val start = cursor - found.behindCursor
                selectionEnd = cursor + found.aheadOfCursor
                cursor = start
            }
            type(correction.replaced)
            recent.forget(correction)
            recent.moved(correction.start + correction.inserted.length, correction.replaced.length - correction.inserted.length)
        }
    }

    @Test
    fun `a word changed some words ago is offered as typed when the cursor comes back to it`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("cat and left")
        assertNull(field.offered(), "at the end of another word")
        field.behind("the")
        assertEquals("teh", field.offered())
        assertEquals("teh", field.offered(knowsPlace = false), "told by the text in front of it alone")
        field.takeBack()
        assertEquals("I saw teh cat and left", field.text)
        assertEquals("I saw teh".length, field.cursor)
        assertNull(field.offered(), "once")
    }

    @Test
    fun `the cursor may stand anywhere in the word but not in front of it`() {
        for (inside in 1..3) {
            val field = Field("I saw ")
            field.correct("teh", "the")
            field.type("cat")
            field.at(6 + inside)
            assertEquals("teh", field.offered(), "$inside letters in")
            field.takeBack()
            assertEquals("I saw teh cat", field.text)
        }
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.at(6)
        assertNull(field.offered())
    }

    @Test
    fun `a double tap on the word finds it too`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.select("the")
        assertTrue(assertNotNull(field.found()).isSelected)
        field.takeBack()
        assertEquals("I saw teh cat", field.text)

        val other = Field("I saw ")
        other.correct("teh", "the")
        other.type("cat")
        other.select("the cat")
        assertNull(other.offered(), "more than the word is selected")
        other.select("th")
        assertNull(other.offered(), "less than the word is selected")
    }

    @Test
    fun `two words typed as one are found as a whole`() {
        val field = Field("that is ")
        field.correct("alot", "a lot")
        field.type("of work")
        field.behind("a lot")
        assertEquals("alot", field.offered())
        field.at(field.cursor - 4)
        assertEquals("alot", field.offered(), "at the first of them")
        field.takeBack()
        assertEquals("that is alot of work", field.text)
    }

    @Test
    fun `the same word elsewhere is the user's own`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("end of the road")
        field.behind("the", nth = 2)
        assertNull(field.offered())
    }

    @Test
    fun `a word that only holds the changed one is another word`() {
        val field = Field("I saw ")
        field.correct("teh", "the", ending = "")
        field.type("n ")
        field.at(9)
        assertNull(field.offered(), "then")

        val possessive = Field("I saw ")
        possessive.correct("jhon", "john", ending = "")
        possessive.type("'s car")
        possessive.at(10)
        assertNull(possessive.offered(), "john's")

        val quoted = Field("I saw '")
        quoted.correct("teh", "the", ending = "'")
        quoted.behind("the")
        assertEquals("teh", quoted.offered(), "a quote is no letter of it")
    }

    @Test
    fun `it is found again after something was written further up`() {
        val field = Field("I went out and saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.at(0)
        field.type("Yesterday ")
        field.behind("the")
        assertEquals("teh", field.offered())
        field.takeBack()
        assertEquals("Yesterday I went out and saw teh cat", field.text)
    }

    @Test
    fun `at the start of the text nothing stands in front of it`() {
        val field = Field()
        field.correct("Teh", "The")
        field.type("cat. The end")
        field.behind("The")
        assertEquals("Teh", field.offered())
        field.behind("The", nth = 2)
        assertNull(field.offered(), "not at every word that starts a sentence")
    }

    @Test
    fun `a revision is one like any other, and the words after it move with it`() {
        val field = Field("a ")
        field.type("whle ")
        field.correct("lto", "lot")
        field.revise("whle", "while")
        field.type("of it")
        field.behind("lot")
        assertEquals("lto", field.offered(), "its place moved, and what stands before it changed")
        field.behind("while")
        assertEquals("whle", field.offered())
        field.takeBack()
        assertEquals("a whle lot of it", field.text)
        field.behind("lot")
        assertEquals("lto", field.offered())
    }

    @Test
    fun `a word written anew at the same place takes the place of the old one`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.correct("cta", "cat")
        field.text = "I saw "
        field.at(6)
        field.correct("thw", "the")
        field.type("cat")
        field.behind("the")
        assertEquals("thw", field.offered())
        field.behind("cat")
        assertNull(field.offered(), "what stood further on was deleted")
    }

    @Test
    fun `a change made in the middle of the text keeps what stands after it`() {
        val field = Field("I ")
        field.type("saw it on the table ")
        field.correct("adn", "and")
        field.type("left")
        field.behind("I ")
        field.correct("jsut", "just")
        field.behind("and")
        assertEquals("adn", field.offered(), "by the text in front of it")
        field.behind("just")
        assertEquals("jsut", field.offered())
    }

    @Test
    fun `only so many are kept, the newest`() {
        val field = Field(limit = 2)
        field.correct("teh", "the")
        field.correct("cta", "cat")
        field.correct("adn", "and")
        field.behind("the")
        assertNull(field.offered())
        field.behind("cat")
        assertEquals("cta", field.offered())
        field.behind("and")
        assertEquals("adn", field.offered())
    }

    @Test
    fun `nothing is offered where the editor does not say where the word stood`() {
        val field = Field("I saw ")
        field.correct("teh", "the", isPlaceKnown = false)
        field.behind("the")
        assertNull(field.offered())
    }

    @Test
    fun `nothing is left once the field is`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.recent.clear()
        field.behind("the")
        assertNull(field.offered())
        assertTrue(field.recent.isEmpty)
    }
}
