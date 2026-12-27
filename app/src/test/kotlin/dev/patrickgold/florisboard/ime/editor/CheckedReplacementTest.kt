package dev.patrickgold.florisboard.ime.editor

import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CheckedReplacementTest {
    private enum class Refusal { SELECTION, PARTIAL, NO_READ, COMMIT, IGNORED_COMMIT }

    /** An editor that never implements deletion. Only a commit over its actual selection can replace text. */
    private class Field(var text: String, at: Int, private val refusal: Refusal? = null) {
        var selection = EditorRange.cursor(at)
        var batches = 0
        var commits = 0
        val connection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "beginBatchEdit" -> { batches++; true }
                "endBatchEdit" -> { batches--; true }
                "finishComposingText" -> true
                "setSelection" -> {
                    val start = args[0] as Int
                    val end = args[1] as Int
                    val partial = refusal == Refusal.PARTIAL && start < end
                    selection = EditorRange(if (partial) start + 1 else start, end)
                    start == end || refusal != Refusal.SELECTION
                }
                "getSelectedText" -> if (refusal == Refusal.NO_READ) null else text.substring(selection.start, selection.end)
                "commitText" -> {
                    commits++
                    if (refusal == null) {
                        val word = args[0].toString().replace('\'', '’')
                        text = text.replaceRange(selection.start, selection.end, word)
                        selection = EditorRange.cursor(selection.start + word.length)
                    }
                    refusal != Refusal.COMMIT
                }
                "getTextBeforeCursor" -> text.take(selection.start).takeLast(args[0] as Int)
                "getTextAfterCursor" -> text.drop(selection.end).take(args[0] as Int)
                else -> error("Unexpected call to ${method.name}")
            }
        } as InputConnection

        fun snapshot(offset: Int = 0) = EditorContent(
            text.drop(offset), offset, selection.translatedBy(-offset), EditorRange.Unspecified, EditorRange.Unspecified,
        )
    }

    @Test
    fun `correct the phrase and keep the editor's apostrophe and line break`() {
        val field = Field("I think there going to\n", 23)
        val result = assertNotNull(field.connection.replaceMatchingText(
            field.snapshot(2), "think there going to\n", 15, "they're going to\n",
        ))
        assertEquals("think they’re going to\n", result.before)
        assertEquals("I think they’re going to\n", field.text)
        assertEquals(EditorRange.cursor(field.text.length), field.selection)
        assertEquals(0, field.batches)
    }

    @Test
    fun `restore a word with the cursor at its start middle or end`() {
        for (left in listOf(0, 2, 5)) {
            val field = Field("Test their dog", 5 + left)
            val result = assertNotNull(field.connection.replaceMatchingText(
                field.snapshot(2), "st " + "their".take(left), left, "there", "their".drop(left) + " dog", 5 - left,
            ))
            assertEquals("st there", result.before)
            assertEquals(" dog", result.after)
            assertEquals("Test there dog", field.text)
            assertEquals(EditorRange.cursor(10), field.selection)
            assertEquals(0, field.batches)
        }
    }

    @Test
    fun `a refused selection or write leaves the word and cursor in place`() {
        for (refusal in Refusal.entries) {
            val field = Field("Test their dog", 7, refusal)
            assertNull(field.connection.replaceMatchingText(field.snapshot(), "Test th", 2, "there", "eir dog", 3))
            assertEquals("Test their dog", field.text)
            assertEquals(EditorRange.cursor(7), field.selection)
            assertEquals(0, field.batches)
            assertEquals(if (refusal == Refusal.COMMIT || refusal == Refusal.IGNORED_COMMIT) 1 else 0, field.commits)
        }
    }

    @Test
    fun `leave a user selection or an unknown position alone`() {
        val field = Field("Test their", 10)
        val content = field.snapshot()
        for (snapshot in listOf(
            content.copy(offset = -1),
            content.copy(localSelection = EditorRange(5, 10)),
            content.copy(localSelection = EditorRange.Unspecified),
            content.copy(text = "Test there"),
        )) {
            assertNull(field.connection.replaceMatchingText(snapshot, "their", 5, "there"))
        }
        assertNull(field.connection.replaceMatchingText(content, "their", -1, "there"))
        assertNull(field.connection.replaceMatchingText(content, "their", 6, "there"))
        assertNull(field.connection.replaceMatchingText(content, "their", 0, "there"))
        assertNull(field.connection.replaceMatchingText(content, "their", 5, "there", "", 1))
        assertEquals(0, field.commits)
        assertEquals(EditorRange.cursor(10), field.selection)
    }
}
