package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.endsAsWritten
import dev.patrickgold.florisboard.ime.editor.holdsAsWritten
import dev.patrickgold.florisboard.ime.editor.readsAs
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
 * A word may be changed twice: `nwe` to "new" at its own Space, and to "New" once "york" follows. Both changes are kept,
 * so that the last one can be taken back alone, and whoever comes back to the word later is offered what was typed.
 *
 * A changed word can also be taken back by hand, as everybody does who knows of no other way: deleted, and typed again
 * as before. Whoever does that has said what was meant ([deleted], [wordEnded]). And one taken back at once stays so
 * where it stands ([takenBack]), also when the user only wanted the space behind it gone.
 *
 * Written on the main thread only. The strip asks from another one, so the list is replaced as a whole.
 */
internal class RecentCorrections(private val limit: Int = 20) {
    /**
     * A [correction] and the text that stood in front of its word, as far as it is compared ([CONTEXT_LENGTH]), with
     * the [others] its word could have become ([otherReadings]). [isReopened] once the user has begun to delete the
     * word: it is no longer the keyboard's, and what is typed there next shows what was wrong with it. [isTakenBack]
     * once the typed word stands there again. [textBehind] is how much stood behind the word when it was changed.
     */
    data class Entry(
        val correction: AutoCorrection,
        val before: String,
        val others: List<SuggestionCandidate> = emptyList(),
        val isReopened: Boolean = false,
        val isTakenBack: Boolean = false,
        val textBehind: Int = MARK_AND_SPACE_LENGTH,
        // Both capitals went back together. Deleting the first word will discard the last word's own entry.
        val lastOfName: AutoCorrection? = null,
    ) {
        /** Where the word that stands there now ends. */
        val end: Int get() = correction.start + (if (isTakenBack) correction.replaced else correction.inserted).length

        /** Whether the keyboard's word stands there, whole as it was written. */
        val isStanding: Boolean get() = !isReopened && !isTakenBack
    }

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
     * same word and is not kept. [others] are the readings the change was chosen over, [textBehind] the length of what
     * stood behind the word already: the next word, where that showed this one to be a slip.
     */
    fun noted(
        correction: AutoCorrection,
        textBefore: String,
        atEndOfText: Boolean,
        others: List<SuggestionCandidate> = emptyList(),
        textBehind: Int = 0,
    ) {
        if (correction.start < 0) return
        val replacedUpTo = correction.start + correction.replaced.length
        val behind = maxOf(textBehind, MARK_AND_SPACE_LENGTH)
        val standing = entries.mapNotNull {
            when {
                // A later word restored the original. Do not offer a change from the original to itself.
                it.leadsTo(correction) && it.correction.replacedReads(correction.inserted) -> null
                it.leadsTo(correction) -> it.copy(textBehind = maxOf(it.textBehind, behind))
                it.end <= correction.start || !atEndOfText && it.correction.start >= replacedUpTo -> it
                else -> null
            }
        }
        val entry = Entry(correction, textBefore.takeLast(CONTEXT_LENGTH), others, textBehind = behind)
        entries = (listOf(entry) + standing).take(limit)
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
        entries.asSequence().map(::sinceTyped).firstNotNullOfOrNull { entry ->
            if (!entry.isStanding) {
                null
            } else if (selected.isEmpty()) {
                entry.atCursor(textBefore, textAfter, start)
            } else {
                Found(entry, behindCursor = 0, isSelected = true)
                    .takeIf {
                        selected.readsAs(entry.correction.inserted) && entry.standsBetween(textBefore, start, textAfter)
                    }
            }
        }

    /** The changes that still stand in [text], which begins at [start] in the editor, from the last to the first. */
    fun within(text: String, start: Int): List<AutoCorrection> = entries
        .filter { it.isStanding && it.correction.start >= start && start >= 0 }
        .map { sinceTyped(it).correction }
        .filter { text.holdsAsWritten(it.inserted, it.start - start) }
        .sortedByDescending { it.start }

    /** Whether this change stands and wrote the very word that [later] changed once more. */
    private fun Entry.leadsTo(later: AutoCorrection): Boolean =
        isStanding && correction.start == later.start && correction.inserted.readsAs(later.replaced)

    /** [entry] with all that was changed at its word before: from what the user typed to what stands there. */
    private fun sinceTyped(entry: Entry): Entry {
        val older = entries.dropWhile { it !== entry }.drop(1)
        val earlier = older.firstOrNull { it.leadsTo(entry.correction) } ?: return entry
        val typed = sinceTyped(earlier)
        val replaced = typed.correction.replaced
        val correction = entry.correction
        return entry.copy(
            correction = correction.copy(replaced = replaced, change = silentChangeOf(replaced, correction.inserted)),
            others = entry.others.ifEmpty { typed.others },
        )
    }

    private fun Entry.atCursor(textBefore: String, textAfter: String, cursor: Int): Found? {
        val word = correction.inserted
        for (behind in word.length downTo 1) {
            if (!textBefore.endsAsWritten(word.take(behind)) || !textAfter.holdsAsWritten(word.drop(behind))) continue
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
        return start >= 0 && start == correction.start || textBefore.takeLast(CONTEXT_LENGTH).readsAs(before)
    }

    private fun endsInsideWord(text: String): Boolean {
        val last = text.lastOrNull() ?: return false
        return last.isLetterOrDigit() ||
            (last == '\'' || last == '’') && text.getOrNull(text.length - 2)?.isLetter() == true
    }

    /**
     * The keyboard deleted the text from [from] back to [to], or a letter is typed over it, and the field holds nothing
     * more when [leavesEmpty]. A word deleted into, or up to its start, is reopened when no more than it went, with the
     * mark and the space that ended it, or with the next word where that was written when it was changed. Otherwise it
     * is let go of: whoever writes a whole sentence anew may well make the same slip again, and that the deleting
     * stopped at this very word says little.
     */
    fun deleted(from: Int, to: Int, leavesEmpty: Boolean) {
        if (to < 0 || from <= to) return
        if (from != deletedTo) deletedFrom = from
        deletedTo = to
        isEmptiedByUser = leavesEmpty
        entries = entries.mapNotNull { entry ->
            val start = entry.correction.start
            when {
                to >= entry.end -> entry
                from <= start -> entry.copy(correction = entry.correction.copy(start = start - (from - to)))
                to < start || deletedFrom > entry.end + entry.textBehind -> null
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
     * [word], which began at [start], has ended. Returns the change that is thereby taken back for good: it was
     * reopened there, and the word reads again as it was typed at first. Reopened is not again, whatever the word
     * reads.
     *
     * A word taken back and only ended anew, because the space behind it went, stays as well ([staysAsTyped]), but says
     * nothing yet of the next time: the backspace may have been meant for the space all along.
     */
    fun wordEnded(word: String, start: Int): AutoCorrection? {
        val open = entries.filter { it.isOpenAt(start) }.ifEmpty { return null }
        val asTyped = open.firstOrNull { it.correction.replacedReads(word) }
        if (asTyped?.isReopened == false) return null
        entries = entries - open.toSet()
        if (asTyped?.lastOfName != null) {
            // Retyping "new" alone says nothing about "New Jersey". Keep the refusal local to "new york".
            entries = listOf(asTyped.copy(isReopened = false)) + entries
            return null
        }
        return asTyped?.correction
    }

    /** Whether [word] at [start], were it to end now, is one the user took back or typed again: Space leaves it. */
    fun staysAsTyped(word: String, start: Int): Boolean =
        entries.any { entry ->
            val last = entry.lastOfName
            entry.isOpenAt(start) && entry.correction.replacedReads(word) ||
                last != null && !entry.isReopened && start == entry.end + 1 && last.replacedReads(word)
        }

    private fun Entry.isOpenAt(start: Int) = !isStanding && start >= 0 && correction.start == start

    private fun Entry.isReopenedAt(start: Int) = isReopened && start >= 0 && correction.start == start

    /**
     * Whether [word] is the typed one again, or that goes on behind an apostrophe or a hyphen: whoever took back
     * `colonel` means `cornel` in `cornel's` too. Its case only counts where the case was all that was changed, and
     * then `i` says nothing of `i'm`.
     */
    private fun AutoCorrection.replacedReads(word: String): Boolean {
        if (change == SilentChange.CAPITAL) return word.readsAs(replaced)
        val next = word.getOrNull(replaced.length)
        return word.lowercase().holdsAsWritten(replaced.lowercase()) &&
            (next == null || next in RevisionTracker.WORD_GOES_ON)
    }

    /**
     * The typed word of [correction] was put back by the user. It is not to be changed again where it stands, although
     * the next key may show that nothing is to be learned from it. A change of that very word before this one stands.
     */
    fun takenBack(correction: AutoCorrection, lastOfName: AutoCorrection? = null) {
        if (correction.start < 0) return
        val known = entries.firstOrNull { it.isOf(correction) }
        val entry = (known ?: Entry(correction, before = "")).copy(
            correction = correction, isTakenBack = true,
            lastOfName = lastOfName?.takeIf { it.change == SilentChange.CAPITAL },
        )
        val others = entries.filterNot {
            it.isOf(correction) || it.correction.start == correction.start && !it.leadsTo(correction)
        }
        entries = (listOf(entry) + others).take(limit)
    }

    /** [correction] no longer matters. */
    fun forget(correction: AutoCorrection) {
        entries = entries.filterNot { it.isOf(correction) }
    }

    private fun Entry.isOf(other: AutoCorrection) =
        correction.start == other.start && correction.inserted == other.inserted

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
    return filter { it is WordSuggestionCandidate && !it.reads(taken.text) && !it.reads(typed) }
        .take(MAX_OTHER_READINGS)
}

private fun SuggestionCandidate.reads(word: CharSequence) = text.toString().equals(word.toString(), ignoreCase = true)

/** With the typed word in front of them they fill a strip of three, and the changed word's own suggestions follow. */
private const val MAX_OTHER_READINGS = 2
