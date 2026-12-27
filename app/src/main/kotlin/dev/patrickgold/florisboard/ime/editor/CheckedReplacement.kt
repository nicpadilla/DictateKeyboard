package dev.patrickgold.florisboard.ime.editor

import android.view.inputmethod.InputConnection

internal class ConfirmedText(val before: String, val after: String)

/** Restore the cursor even if the editor selected only part of the requested text. */
internal fun InputConnection.selectMatchingText(cursor: Int, from: Int, target: String): Boolean {
    if (setSelection(from, from + target.length) && getSelectedText(0)?.readsAs(target) == true) return true
    setSelection(cursor, cursor)
    return false
}

/**
 * Some editors acknowledge a deletion but leave the word in place. Select the whole change and check it
 * before writing, so a correction or undo cannot append a second copy. Never guess an absolute position
 * from a partial window. An editor may also accept a selection but ignore the write. In that case leave
 * the cursor where it started so the next key does not erase the word.
 */
internal fun InputConnection.replaceMatchingText(
    content: EditorContent,
    before: String,
    deleteBefore: Int,
    text: CharSequence,
    after: String = "",
    deleteAfter: Int = 0,
): ConfirmedText? {
    val cursor = content.selection
    if (content.offset < 0 || !cursor.isCursorMode || deleteBefore !in 0..before.length ||
        deleteAfter !in 0..after.length || deleteBefore > cursor.start || cursor.start > Int.MAX_VALUE - deleteAfter
    ) return null
    if (!content.textBeforeSelection.endsAsWritten(before) || !content.textAfterSelection.holdsAsWritten(after)) {
        return null
    }
    val target = before.takeLast(deleteBefore) + after.take(deleteAfter)
    if (target.isEmpty()) return null
    val from = cursor.start - deleteBefore
    beginBatchEdit()
    try {
        finishComposingText()
        if (!selectMatchingText(cursor.start, from, target)) return null
        if (!commitText(text, 1)) {
            setSelection(cursor.start, cursor.start)
            return null
        }
    } finally {
        endBatchEdit()
    }

    val expected = before.dropLast(deleteBefore) + text
    val confirmed = getTextBeforeCursor(expected.length, 0)?.toString()
    if (confirmed == null || !confirmed.readsAs(expected)) {
        if (getSelectedText(0)?.readsAs(target) == true) setSelection(cursor.start, cursor.start)
        return null
    }
    if (deleteAfter == 0) return ConfirmedText(confirmed, after)
    val expectedAfter = after.drop(deleteAfter)
    val remaining = getTextAfterCursor(expectedAfter.length.coerceAtLeast(1), 0)?.toString() ?: return null
    return if (remaining.readsAs(expectedAfter)) ConfirmedText(confirmed, remaining) else null
}
