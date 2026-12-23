package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.wordTailLength

/**
 * The silent changes made last in the field being written in, so that the typed word can be offered back when the
 * cursor returns to one of them later: a change is often seen only when the text is read over.
 *
 * The keyboard's own memory, and not the marks a text field can keep with its text, because next to no editor but the
 * plain Android one keeps those: a browser, Compose and Flutter drop them. Held in memory only, and let go of with the
 * field.
 *
 * Nothing here is told about what the user types elsewhere in the text, or what the app does to it. So a change proves
 * itself by the text around the cursor before it is offered or taken back ([find]).
 *
 * Written on the main thread only. The strip asks from another one, so the list is replaced as a whole.
 */
internal class RecentCorrections(private val limit: Int = 20) {
    /** A [correction] and the text that stood in front of its word, as far as it is compared ([CONTEXT_LENGTH]). */
    data class Entry(val correction: AutoCorrection, val before: String)

    /**
     * The word of [entry] at the cursor: [behindCursor] of its characters stand in front of the cursor and
     * [aheadOfCursor] after it, or the whole of it is selected.
     */
    class Found(val entry: Entry, val behindCursor: Int, val isSelected: Boolean) {
        val aheadOfCursor: Int get() = entry.correction.inserted.length - behindCursor
    }

    /** Newest first. */
    @Volatile
    private var entries: List<Entry> = emptyList()

    val isEmpty: Boolean get() = entries.isEmpty()

    /**
     * [correction] was just written behind [textBefore], with nothing after the cursor when [atEndOfText]: what is
     * known of the same place, or of one further on in a text that ends here, was deleted since. A change without a
     * known place cannot be told from another of the same word and is not kept.
     */
    fun noted(correction: AutoCorrection, textBefore: String, atEndOfText: Boolean) {
        if (correction.start < 0) return
        val replacedUpTo = correction.start + correction.replaced.length
        val standing = entries.filter { (known) ->
            val isBefore = known.start + known.inserted.length <= correction.start
            isBefore || !atEndOfText && known.start >= replacedUpTo
        }
        entries = (listOf(Entry(correction, textBefore.takeLast(CONTEXT_LENGTH))) + standing).take(limit)
    }

    /** The keyboard changed the text in front of [editEnd] by [delta] characters: the words after it moved along. */
    fun moved(editEnd: Int, delta: Int) {
        if (delta == 0) return
        entries = entries.map { entry ->
            val start = RevisionTracker.shifted(entry.correction.start, editEnd, delta)
            if (start == entry.correction.start) entry else entry.copy(correction = entry.correction.copy(start = start))
        }
    }

    /**
     * The change the cursor stands at: inside its word or right behind it, not in front of it, where the user is at the
     * word before; or exactly that word [selected], as by a double tap. [start] is where the cursor or the selection
     * begins in the editor, or -1 where that is not known.
     *
     * The word has to stand there whole, and be that very one: at the same place, or with the same text in front of it,
     * which finds it again after something was written further up. The same word elsewhere is the user's own.
     */
    fun find(textBefore: String, selected: String, textAfter: String, start: Int): Found? =
        entries.firstNotNullOfOrNull { entry ->
            if (selected.isEmpty()) {
                entry.atCursor(textBefore, textAfter, start)
            } else {
                Found(entry, behindCursor = 0, isSelected = true)
                    .takeIf { selected == entry.correction.inserted && entry.standsBetween(textBefore, start, textAfter) }
            }
        }

    private fun Entry.atCursor(textBefore: String, textAfter: String, cursor: Int): Found? {
        val word = correction.inserted
        for (behind in word.length downTo 1) {
            if (!textBefore.endsWith(word.take(behind)) || !textAfter.startsWith(word.drop(behind))) continue
            val start = if (cursor >= 0) cursor - behind else -1
            if (standsBetween(textBefore.dropLast(behind), start, textAfter.drop(word.length - behind))) {
                return Found(this, behind, isSelected = false)
            }
        }
        return null
    }

    /** Whether the word at [start], between [textBefore] and [textAfter], is a whole one and this entry's. */
    private fun Entry.standsBetween(textBefore: String, start: Int, textAfter: String): Boolean {
        if (endsInsideWord(textBefore) || wordTailLength(textAfter) > 0) return false
        return start >= 0 && start == correction.start || textBefore.takeLast(CONTEXT_LENGTH) == before
    }

    private fun endsInsideWord(text: String): Boolean {
        val last = text.lastOrNull() ?: return false
        return last.isLetterOrDigit() || (last == '\'' || last == '’') && text.getOrNull(text.length - 2)?.isLetter() == true
    }

    /** [correction] was taken back, or no longer matters. */
    fun forget(correction: AutoCorrection) {
        entries = entries.filterNot { (known) ->
            known.start == correction.start && known.inserted == correction.inserted
        }
    }

    /** The field was left, or its text is gone. */
    fun clear() {
        entries = emptyList()
    }

    private companion object {
        /** Enough to tell one place of a word from another, and little enough that most edits lie further away. */
        const val CONTEXT_LENGTH = 12
    }
}
