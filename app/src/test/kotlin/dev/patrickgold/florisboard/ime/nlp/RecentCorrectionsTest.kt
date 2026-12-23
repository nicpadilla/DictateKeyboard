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

        /** Typed on the keys, which the keyboard knows of. */
        private fun typeKeys(typed: String) {
            for (key in typed) {
                type(key.toString())
                recent.moved(cursor - 1, 1)
            }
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
            typeKeys(typed)
            val before = text.take(cursor - typed.length)
            val change = if (typed.equals(corrected, ignoreCase = true)) SilentChange.CAPITAL else SilentChange.CORRECTION
            recent.noted(
                AutoCorrection(corrected, typed, change, start = if (isPlaceKnown) before.length else -1),
                textBefore = before,
                atEndOfText = cursor == text.length,
            )
            recent.moved(cursor, corrected.length - typed.length)
            text = before + corrected + text.drop(cursor)
            at(before.length + corrected.length)
            typeKeys(ending)
        }

        /** The word before the last one is revised once the last one has ended, as in "a while lot ". */
        fun revise(typed: String, revised: String) {
            val start = text.lastIndexOf(typed)
            text = text.replaceRange(start, start + typed.length, revised)
            at(cursor + revised.length - typed.length)
            recent.noted(
                AutoCorrection(revised, typed, SilentChange.CORRECTION, start), text.take(start), atEndOfText = false,
            )
            recent.moved(start + typed.length, revised.length - typed.length)
        }

        /** Backspace, [times] times: a letter each, or what is selected. */
        fun backspace(times: Int = 1) = repeat(times) {
            val from = selectionEnd
            val to = if (cursor == selectionEnd) cursor - 1 else cursor
            text = text.removeRange(to, from)
            at(to)
            recent.deleted(from, to, leavesEmpty = text.isEmpty())
        }

        /**
         * [word] typed by the user, over what is selected if anything is, and ended. Returns the word the keyboard had
         * made of it before, when this takes that back.
         */
        fun write(word: String, ending: String = " "): String? {
            recent.writing(isFieldEmpty = text.isEmpty())
            if (selectionEnd > cursor) recent.deleted(selectionEnd, cursor, leavesEmpty = false)
            val start = cursor
            typeKeys(word)
            val isTypedAgain = recent.isTypedAgain(word, start)
            val takenBack = recent.wordEnded(word, start)?.inserted
            assertEquals(takenBack != null, isTypedAgain, "the strip says beforehand what Space will do")
            typeKeys(ending)
            return takenBack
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

    @Test
    fun `a changed word deleted and typed again as before is taken back`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace("the ".length)
        assertEquals("the", field.write("teh"))
        assertEquals("I saw teh ", field.text)
        field.backspace("teh ".length)
        assertNull(field.write("teh"), "once")

        val inPart = Field("I saw ")
        inPart.correct("teh", "the")
        inPart.type("cat")
        inPart.behind("the")
        inPart.backspace(2)
        inPart.type("eh")
        assertEquals("the", inPart.recent.wordEnded("teh", 6)?.inserted, "two of its letters deleted, two typed")
    }

    @Test
    fun `typed over the selected word it is taken back too`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.select("the")
        assertEquals("the", field.write("teh", ending = ""))
        assertEquals("I saw teh cat", field.text)
    }

    @Test
    fun `another word typed in its place takes nothing back`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace("the ".length)
        assertNull(field.write("ten"))
        field.backspace("ten ".length)
        assertNull(field.write("teh"), "that slip is judged like any other")
    }

    @Test
    fun `a word that is being deleted is not offered as typed`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace(2)
        field.type("e")
        assertNull(field.offered())
    }

    @Test
    fun `whoever deletes more than the word starts afresh`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace("w the ".length)
        field.type("w ")
        assertNull(field.write("teh"))

        // Also where the deleting stops exactly at the word, or in it, key by key or all at once.
        for (left in listOf("I saw ", "I saw t")) {
            val long = Field("I saw ")
            long.correct("teh", "the")
            long.type("cat runing over the road")
            long.backspace(long.text.length - left.length)
            assertNull(long.write("teh".drop(left.length - 6)), left)

            val swiped = Field("I saw ")
            swiped.correct("teh", "the")
            swiped.type("cat runing over the road")
            swiped.at(left.length)
            swiped.selectionEnd = swiped.text.length
            swiped.backspace()
            assertEquals(left, swiped.text)
            assertNull(swiped.write("teh".drop(left.length - 6)), left)
        }

        val whole = Field()
        whole.correct("Teh", "The")
        whole.type("cat sat")
        whole.backspace("The cat sat".length)
        assertNull(whole.write("Teh"), "the whole text deleted, where nothing stands before the word")

        val selected = Field()
        selected.correct("Teh", "The")
        selected.type("cat sat")
        selected.select("The cat sat")
        assertNull(selected.write("Teh"), "all of it typed over")
    }

    @Test
    fun `the first word of a text can be typed again as well`() {
        val field = Field()
        field.correct("Teh", "The", ending = ". ")
        field.backspace("The. ".length)
        assertEquals("", field.text)
        assertEquals("The", field.write("teh"), "whatever its case")
    }

    @Test
    fun `where only the case was changed the case has to be the typed one`() {
        val field = Field("on ")
        field.correct("monday", "Monday")
        field.backspace("Monday ".length)
        assertNull(field.write("Monday"))

        val again = Field("on ")
        again.correct("monday", "Monday")
        again.backspace("Monday ".length)
        assertEquals("Monday", again.write("monday"))
    }

    @Test
    fun `what the app emptied is another text`() {
        val sent = Field()
        sent.correct("Teh", "The")
        sent.text = ""
        sent.at(0)
        assertNull(sent.write("Teh"))
        assertTrue(sent.recent.isEmpty)

        val deletedThenSent = Field()
        deletedThenSent.correct("Teh", "The")
        deletedThenSent.backspace("The ".length)
        deletedThenSent.recent.emptied()
        assertEquals("The", deletedThenSent.write("Teh"), "the report of a field the user emptied")
        deletedThenSent.correct("cta", "cat")
        deletedThenSent.text = ""
        deletedThenSent.recent.emptied()
        assertTrue(deletedThenSent.recent.isEmpty)
    }

    @Test
    fun `what is deleted further up moves the words after it`() {
        val field = Field("I really saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.behind("really ")
        field.backspace("really ".length)
        field.behind("the")
        assertEquals("teh", field.offered())
        field.backspace("the".length)
        assertEquals("the", field.write("teh", ending = ""))
        assertEquals("I saw teh cat", field.text)
    }

    @Test
    fun `a word replaced further up leaves the next one where it is`() {
        for (other in listOf("dog", "elephant", "ox")) {
            val field = Field("I saw the cat ")
            field.correct("adn", "and")
            field.type("left")
            field.behind("cat")
            field.backspace("cat".length)
            field.write(other, ending = "")
            field.behind("and")
            assertEquals("adn", field.offered(), other)
        }
    }

    @Test
    fun `a word corrected further up leaves the next one where it is`() {
        for ((typed, corrected) in listOf("jsut" to "just", "occured" to "occurred", "tthhe" to "the")) {
            val field = Field("I ")
            field.type("saw ")
            field.correct("adn", "and")
            field.type("left")
            field.at(2)
            field.correct(typed, corrected)
            field.behind("and")
            assertEquals("adn", field.offered(), corrected)
        }
        val field = Field("a ")
        field.type("whhhle ")
        field.correct("lto", "lot")
        field.revise("whhhle", "while")
        field.behind("lot")
        assertEquals("lto", field.offered(), "the word behind a revision that made the text shorter")
    }

    @Test
    fun `all that was changed in a name is put back at once`() {
        val field = Field("teh mail is ")
        field.correct("jhon", "john", ending = "-")
        field.correct("smtih", "smith", ending = "-")
        field.type("lee")
        val start = "teh mail is ".length
        val name = field.text.drop(start)
        assertEquals("john-smith-lee", name)
        val changes = field.recent.within(name, start)
        assertEquals(listOf("smtih", "jhon"), changes.map { it.replaced })
        assertEquals("jhon-smtih-lee", changes.takenOutOf(name, start))

        assertEquals(listOf("smtih"), field.recent.within("smith-lee", start + 5).map { it.replaced }, "and none before it")
        assertEquals(emptyList(), field.recent.within("mark-smyth-lee", start), "nothing that no longer stands")
        assertEquals(emptyList(), field.recent.within(name, -1), "nor where the place is not known")

        // Of another length than what was typed.
        val longer = Field("")
        longer.correct("recieved", "received", ending = "-")
        longer.correct("tommorow", "tomorrow", ending = "-")
        longer.correct("occured", "occurred", ending = ".")
        assertEquals("recieved-tommorow-occured.", longer.recent.within(longer.text, 0).takenOutOf(longer.text, 0))
    }

    @Test
    fun `what else the word could have become comes with it`() {
        fun word(text: String, isTaken: Boolean = false) =
            WordSuggestionCandidate(text, isEligibleForAutoCommit = isTaken)
        val strip = listOf(word("tge"), word("the", isTaken = true), word("The"), word("tie"), word("tee"), word("toe"))
        val others = strip.otherReadings(typed = "tge")
        assertEquals(listOf("tie", "tee"), others.map { it.text }, "neither the typed word nor the one taken")
        assertEquals(emptyList(), strip.drop(2).otherReadings(typed = "tge"), "nothing taken, nothing to choose over")

        val recent = RecentCorrections()
        fun noted(inserted: String) = recent.noted(
            AutoCorrection(inserted, "tge", SilentChange.CORRECTION, start = 6), "I saw ", atEndOfText = true, others,
        )
        noted("the")
        assertEquals(others, recent.find("I saw the", "", " cat", start = 9)?.others)
        assertEquals(emptyList(), recent.find("I saw ", "the", " cat", start = 6)?.others, "selected")
        noted("t he")
        assertEquals(emptyList(), recent.find("I saw t he", "", " cat", start = 10)?.others, "two words")
    }
}
