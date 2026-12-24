package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoCommitContextTest {
    private fun composing(word: String, before: String = "", offset: Int = 0): EditorContent {
        val text = before + word
        return EditorContent(
            text, offset, EditorRange(text.length, text.length),
            EditorRange(before.length, text.length), EditorRange(before.length, text.length),
        )
    }

    @Test
    fun `a correction can apply to the same unfinished word`() {
        assertTrue(autoCommitContextMatches(composing("teh", "read "), composing("teh", "read ")))
    }

    @Test
    fun `finishing or changing a word invalidates its earlier correction`() {
        val source = composing("teh")
        assertFalse(autoCommitContextMatches(source, composing("tehran")))
        assertFalse(autoCommitContextMatches(source, composing("ten")))
        assertFalse(autoCommitContextMatches(source, composing("", "teh ")))
    }

    @Test
    fun `same spelling elsewhere or in different context is not the same request`() {
        assertFalse(autoCommitContextMatches(composing("teh", "read "), composing("teh", "make ")))
        assertFalse(autoCommitContextMatches(composing("teh"), composing("teh", offset = 40)))
        val source = composing("teh")
        assertFalse(autoCommitContextMatches(source, source.copy(localSelection = EditorRange(0, 3))))
        assertFalse(autoCommitContextMatches(EditorContent.Unspecified, EditorContent.Unspecified))
    }

    private class Provider(override val forcesSuggestionOn: Boolean) : SuggestionProvider by FallbackNlpProvider

    @Test
    fun `a field that lets nothing be changed unasked keeps the offers and loses the mark`() {
        val typed = WordSuggestionCandidate("teh")
        val fix = WordSuggestionCandidate("the", isEligibleForAutoCommit = true, sourceProvider = Provider(false))
        val strip = listOf(typed, fix, WordSuggestionCandidate("ten"))
        assertEquals(strip, strip.markedWhere { true })
        val offers = strip.markedWhere { false }
        assertEquals(strip.map { it.text }, offers.map { it.text })
        assertTrue(offers.none { it.isEligibleForAutoCommit })
    }

    @Test
    fun `the field is asked only when there is something to refuse`() {
        val strip = listOf(WordSuggestionCandidate("the"), WordSuggestionCandidate("ten"))
        assertEquals(strip, strip.markedWhere { error("nothing is marked") })
    }

    @Test
    fun `a shape-based language goes on writing its characters`() {
        val strip = listOf(
            WordSuggestionCandidate("我", isEligibleForAutoCommit = true, sourceProvider = Provider(true)),
            WordSuggestionCandidate("找"),
        )
        assertEquals(strip, strip.markedWhere { false })
    }

    @Test
    fun `a word right before a mark of code or an address stays`() {
        val fix = WordSuggestionCandidate("print", isEligibleForAutoCommit = true, sourceProvider = Provider(false))
        for (mark in "@#$%&_=+\\|<([{/^~") assertFalse(mayTakeAtMark(fix, "pritn", mark), "$mark")
        for (mark in ".,;:!?-*\"\u201D)]}>\u2026\n") assertTrue(mayTakeAtMark(fix, "pritn", mark), "$mark")
        assertTrue(mayTakeAtMark(fix, "pritn", null))
        // The character a shape-based language writes is no correction.
        val character = WordSuggestionCandidate("我", isEligibleForAutoCommit = true, sourceProvider = Provider(true))
        assertTrue(mayTakeAtMark(character, "q", '('))
    }

    @Test
    fun `a correction may stand back at a line break alone`() {
        val fix = WordSuggestionCandidate("milk", isEligibleForAutoCommit = true, notAtLineBreak = true)
        assertFalse(mayTakeAtMark(fix, "mlik", '\n'))
        for (mark in listOf(null, '.', ',', '-')) assertTrue(mayTakeAtMark(fix, "mlik", mark), "$mark")
    }

    @Test
    fun `an at sign, a path behind a host and a small letter behind a stop make an address of the name before them`() {
        assertEquals("cornel-holton", nameBefore("write to cornel-holton"))
        assertEquals("a.b_c-d+1", nameBefore("(a.b_c-d+1"))
        assertEquals("", nameBefore("hello "))
        for ((name, next) in listOf(
            "cornel-holton" to "@", "anna" to "@", "my-site.com" to "/", "my-site." to "c", "tim-one.github." to "i",
        )) {
            assertTrue(beginsAddress(name, next), name + next)
        }
        for ((name, next) in listOf(
            "" to "@", "well-known" to "/", "wait..." to "w", "wait...so" to "/", "well-known." to "B", "well-known" to "s",
            "well-" to "k", "." to "n", "well-known." to " ", "well-known" to ".",
        )) {
            assertFalse(beginsAddress(name, next), name + next)
        }
    }

    @Test
    fun `what one key writes at once makes an address as if it were typed letter by letter`() {
        for ((name, next) in listOf(
            "cornel-holton" to "@gmail.com", "my-site" to ".com", "my-site" to ".co.uk", "my-site" to ".7",
            "tim-one" to ".github.io/x", "cornel-" to "holton@web.de", "my-site.com" to "/home",
        )) {
            assertTrue(beginsAddress(name, next), name + next)
        }
        for ((name, next) in listOf(
            "" to "@gmail.com", "well-known" to "...", "well-known" to "!!", "well-known" to "->",
            "well-known" to "/home", "well-known" to ". ", "well-known" to " me@web.de", "well-known" to "",
            "well-known" to ".Net", "wait.." to ".com",
        )) {
            assertFalse(beginsAddress(name, next), name + next)
        }
    }

    @Test
    fun `an ending of its own key goes on with the word before it`() {
        for (key in listOf(".com", ".co.uk", ".de/", ":8080", ".7")) assertTrue(holdsNameTogether(key), key)
        for (key in listOf(".", "...", "!!", "->", ":)", ":D", ". ", "", "s", "'s", "\uD83D\uDE00")) {
            assertFalse(holdsNameTogether(key), key)
        }
    }

    @Test
    fun `a small letter or a digit right behind a stop holds a name together`() {
        for (next in listOf("s", "7", "ß", "é")) {
            assertTrue(holdsNameTogether(".", next), next)
            assertTrue(holdsNameTogether(":", next), next)
        }
        // The next sentence, its space forgotten.
        assertFalse(holdsNameTogether(".", "H"))
        assertFalse(holdsNameTogether(".", ""))
        // Where the word had really ended.
        for (boundary in listOf("", " ", ",", "?", "!", "-", ". ", "\n")) assertFalse(holdsNameTogether(boundary, "s"), boundary)
    }
}
