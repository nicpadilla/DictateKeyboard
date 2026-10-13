package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import kotlin.test.Test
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
}
