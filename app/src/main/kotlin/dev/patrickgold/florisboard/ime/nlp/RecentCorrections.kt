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
 * Told of what the keyboard writes and deletes, but not of all of it, and of nothing the app does to the text. So a
 * change proves itself by the text around the cursor before it is offered or taken back ([find]).
 *
 * A changed word can also be taken back by hand, as everybody does who knows of no other way: deleted, and typed again
 * as before. Whoever does that has said what was meant ([deleted], [wordEnded]).
 *
 * Written on the main thread only. The strip asks from another one, so the list is replaced as a whole.
 */
internal class RecentCorrections(private val limit: Int = 20) {
    /**
     * A [correction] and the text that stood in front of its word, as far as it is compared ([CONTEXT_LENGTH]), with
     * the [others] its word could have become ([otherReadings]). [isReopened] once the user has begun to delete the
     * word: it is no longer the keyboard's, and what is typed there next shows what was wrong with it.
     */
    data class Entry(
        val correction: AutoCorrection,
        val before: String,
        val others: List<SuggestionCandidate> = emptyList(),
        val isReopened: Boolean = false,
    )

    /**
     * The word of [entry] at the cursor: [behindCursor] of its characters stand in front of the cursor and
     * [aheadOfCursor] after it, or the whole of it is selected.
     */
    class Found(val entry: Entry, val behindCursor: Int, val isSelected: Boolean) {
        val aheadOfCursor: Int get() = entry.correction.inserted.length - behindCursor

        /**
         * What the word could have become instead, where a pick from the strip replaces all of it: the pick goes over
         * the one word the cursor stands in, so not over a selection, and not over two words made of one.
         */
        val others: List<SuggestionCandidate>
            get() = if (isSelected || entry.correction.inserted.any { it.isWhitespace() }) emptyList() else entry.others
    }

    /** Newest first. */
    @Volatile
    private var entries: List<Entry> = emptyList()

    val isEmpty: Boolean get() = entries.isEmpty()

    /** The place the last delete ended at, and the one the deletes that led there without a break began at. */
    private var deletedTo = -1
    private var deletedFrom = -1

    /** Whether it was the user who deleted the last of the text, who may be about to type it again. */
    private var isEmptiedByUser = false

    /**
     * [correction] was just written behind [textBefore], with nothing after the cursor when [atEndOfText]: what is
     * known of the same place, or of one further on in a text that ends here, was deleted since. What stands after it
     * keeps its place until [moved] says otherwise. A change without a known place cannot be told from another of the
     * same word and is not kept. [others] are the readings the change was chosen over.
     */
    fun noted(
        correction: AutoCorrection,
        textBefore: String,
        atEndOfText: Boolean,
        others: List<SuggestionCandidate> = emptyList(),
    ) {
        if (correction.start < 0) return
        val replacedUpTo = correction.start + correction.replaced.length
        val standing = entries.filter { (known) ->
            val isBefore = known.start + known.inserted.length <= correction.start
            isBefore || !atEndOfText && known.start >= replacedUpTo
        }
        entries = (listOf(Entry(correction, textBefore.takeLast(CONTEXT_LENGTH), others)) + standing).take(limit)
        isEmptiedByUser = false
    }

    /**
     * The keyboard changed the text in front of [editEnd] by [delta] characters: the words after it moved along. A
     * reopened word does not move for what is written at its start, since that is the word typed again.
     */
    fun moved(editEnd: Int, delta: Int) {
        if (delta == 0 || isEmpty) return
        entries = entries.map { entry ->
            val start = RevisionTracker.shifted(entry.correction.start, editEnd, delta)
            if (start == entry.correction.start || entry.isReopenedAt(editEnd)) {
                entry
            } else {
                entry.copy(correction = entry.correction.copy(start = start))
            }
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
            if (entry.isReopened) {
                null
            } else if (selected.isEmpty()) {
                entry.atCursor(textBefore, textAfter, start)
            } else {
                Found(entry, behindCursor = 0, isSelected = true)
                    .takeIf { selected == entry.correction.inserted && entry.standsBetween(textBefore, start, textAfter) }
            }
        }

    /** The changes that still stand in [text], which begins at [start] in the editor, from the last to the first. */
    fun within(text: String, start: Int): List<AutoCorrection> = entries
        .filter { !it.isReopened && it.correction.start >= start && start >= 0 }
        .map { it.correction }
        .filter { text.startsWith(it.inserted, it.start - start) }
        .sortedByDescending { it.start }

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

    /**
     * The keyboard deleted the text from [from] back to [to], or a letter is typed over it, and the field holds nothing
     * more when [leavesEmpty]. A word deleted into, or up to its start, is reopened. One deleted past its start is let
     * go of: whoever writes the whole sentence anew may well make the same slip again.
     *
     * At the start of the field there is nothing further to delete, so deleting this word and clearing the field look the
     * same. There it counts only when no more than the word went, with the mark and the space that ended it.
     */
    fun deleted(from: Int, to: Int, leavesEmpty: Boolean) {
        if (to < 0 || from <= to) return
        if (from != deletedTo) deletedFrom = from
        deletedTo = to
        isEmptiedByUser = leavesEmpty
        entries = entries.mapNotNull { entry ->
            val start = entry.correction.start
            val end = start + entry.correction.inserted.length
            when {
                to >= end -> entry
                from <= start -> entry.copy(correction = entry.correction.copy(start = start - (from - to)))
                to < start || to == 0 && deletedFrom > end + MARK_AND_SPACE_LENGTH -> null
                else -> entry.copy(isReopened = true)
            }
        }
    }

    /** Text is about to be written into the field, which held none when [isFieldEmpty]. */
    fun writing(isFieldEmpty: Boolean) {
        if (isFieldEmpty) emptied()
        isEmptiedByUser = false
    }

    /**
     * The field holds no text any more. When the user did not delete it, the app has sent it, and what is written next
     * at the same place is another text.
     */
    fun emptied() {
        if (!isEmptiedByUser) clear()
    }

    /**
     * [word], which began at [start], has ended. Returns the change that is thereby taken back: it was reopened there,
     * and the word reads again as it was typed at first. Reopened is not again, whatever the word reads.
     */
    fun wordEnded(word: String, start: Int): AutoCorrection? {
        val entry = entries.firstOrNull { it.isReopenedAt(start) } ?: return null
        entries = entries - entry
        return entry.correction.takeIf { it.replacedReads(word) }
    }

    /** Whether [word] at [start], were it to end now, would take a change back ([wordEnded]). */
    fun isTypedAgain(word: String, start: Int): Boolean =
        entries.any { it.isReopenedAt(start) && it.correction.replacedReads(word) }

    private fun Entry.isReopenedAt(start: Int) = isReopened && start >= 0 && correction.start == start

    /** Whether [word] is the typed one again; its case only counts where the case was all that was changed. */
    private fun AutoCorrection.replacedReads(word: String) =
        word.equals(replaced, ignoreCase = change != SilentChange.CAPITAL)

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

        const val MARK_AND_SPACE_LENGTH = 2
    }
}

/**
 * The words Space could have put in place of the typed one instead of the one it takes of these candidates, the best
 * [MAX_OTHER_READINGS] of them: what was meant when the change was the wrong one. Worked out while the word was typed,
 * from its taps and all of its letters. Asked about the changed word later, the dictionary only knows its neighbours.
 */
internal fun List<SuggestionCandidate>.otherReadings(typed: String): List<SuggestionCandidate> {
    val taken = firstOrNull { it.isEligibleForAutoCommit } ?: return emptyList()
    return filter { it is WordSuggestionCandidate && !it.reads(taken.text) && !it.reads(typed) }.take(MAX_OTHER_READINGS)
}

private fun SuggestionCandidate.reads(word: CharSequence) = text.toString().equals(word.toString(), ignoreCase = true)

/** With the typed word in front of them they fill a strip of three, and the changed word's own suggestions follow. */
private const val MAX_OTHER_READINGS = 2
