/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.endsAsWritten
import dev.patrickgold.florisboard.ime.editor.readsAs

/**
 * A word revised one word back (keyboards project, phase 6): [typed], a real word that was most likely a slip of
 * [revised], judged once the word after it, [next], is finished — Gboard's way with "a while lot".
 *
 * Worked out by the provider with the suggestions for [next] while it is typed ([SuggestionProvider.revisionBefore]),
 * from the text before it, and written by the keyboard only once [next] ends at Space or at a mark that ends words.
 *
 * @property typed the exact word or pair of words to replace together.
 * @property start where [typed] begins in the editor, or -1 where the editor's place in its text is not known.
 * @property between what stood between [typed] and [next]: spaces, and a word where that one did not tell yet: "were
 *   all going".
 * @property next the word after it, as it stands once Space has ended it: as typed, or what that was corrected to.
 */
class WordRevision(
    val typed: String,
    val revised: String,
    val start: Int,
    val between: String,
    val next: String,
    /** A spelling fix can reveal a name only now, when both words need their capitals. */
    val capitalizedNext: String? = null,
    /** Require an automatic edit of these exact letters at this position. */
    val correctedFrom: String? = null,
    /** Replace both fragments and their single intervening space in one reversible edit. */
    val joinsNext: Boolean = false,
    /** "Their busy" could still become "their busy schedule" until the sentence ends. */
    val onlyAtSentenceEnd: Boolean = false,
) {
    /** Whether this simply puts the originally typed letters back. */
    val restoresTyped: Boolean get() = correctedFrom == revised

    internal val isCompound: Boolean get() = between == "-"

    /** A hyphen makes one word. Undoing "rom-com" should say nothing about "rom" on its own. */
    internal fun wasUndone(contains: (String, String) -> Boolean): Boolean = when {
        isCompound -> contains(typed + between + next, revised + between + next)
        joinsNext -> contains(typed + between + next, revised)
        else -> contains(typed, revised) || capitalizedNext?.let { last ->
            contains(next, last) || contains(typed + between + next, revised + between + last)
        } == true
    }

    internal fun allowsEnding(mark: Char?): Boolean =
        !onlyAtSentenceEnd || mark == '.' || mark == '?' || mark == '!'

    /** At Enter the line must still end here, with the break exactly one character past the last word. */
    internal fun endedAtLineBreak(before: CharSequence, cursor: Int): Boolean =
        start >= 0 && cursor == start + typed.length + between.length + next.length + 1 && before.endsWith('\n')

    /** Whether nothing but the case changes: `new` in front of `york`. */
    val isCapitalAlone: Boolean get() = silentChangeOf(typed, revised) == SilentChange.CAPITAL
}

/**
 * The edit that writes a [WordRevision] (keyboards project, phase 6): the [typed] word and everything after it before
 * the cursor — [tail]: the spaces, the next word as it now stands and the space or mark that ended it — are replaced by
 * [revised] and the same [tail]. Rewriting the tail with the word keeps the cursor where it was in a single batch
 * edit, in any editor, without having to know where in its text the cursor stands.
 */
internal class RevisionEdit(val typed: String, val revised: String, val tail: String) {
    /** The characters before the cursor the revision replaces. */
    val deleteBefore: Int get() = typed.length + tail.length

    /** The characters before the cursor taking it back replaces, while it still stands ([revisionStands]). */
    val restoreDeleteBefore: Int get() = revised.length + tail.length

    /** Whether nothing but the case changed ([WordRevision.isCapitalAlone]). */
    val isCapitalAlone: Boolean get() = silentChangeOf(typed, revised) == SilentChange.CAPITAL
}

/**
 * The edit that writes [revision], read off [textBeforeCursor], the text the editor holds before the cursor once the
 * word after the revised one has ended (keyboards project, phase 6). Null when that text no longer ends in the typed
 * word, the spaces and the next word — its case aside: a capital such as `I` may have been written at Space — with
 * nothing after them but spaces and marks. Then the revision is not made: the text is not the one it was judged on. An
 * apostrophe the editor has curled is no other text ([readsAs]), and the edit leaves it so.
 *
 * A next word that is still being typed has not ended. One [isNextPicked] from the strip has, also where the cursor
 * stands right behind it, since the text goes on there with a space or a mark of its own.
 */
internal fun revisionEdit(
    textBeforeCursor: CharSequence,
    revision: WordRevision,
    isNextPicked: Boolean = false,
): RevisionEdit? {
    if (revision.typed.isEmpty() || revision.next.isEmpty() || revision.typed == revision.revised) return null
    val text = textBeforeCursor.toString()
    val boundary = text.takeLastWhile { !it.isLetterOrDigit() && it != '\'' && it != '’' }
    if (boundary.isEmpty() && !isNextPicked) return null
    if (!revision.allowsEnding(boundary.firstOrNull())) return null
    val body = text.dropLast(boundary.length)
    if (!body.lowercase().endsAsWritten(revision.next.lowercase())) return null
    val beforeNext = body.dropLast(revision.next.length)
    val typedAndBetween = revision.typed + revision.between
    if (!beforeNext.endsAsWritten(typedAndBetween)) return null
    // The typed word as a whole word: what stands before it, if anything is left of the text, is no letter.
    val before = beforeNext.dropLast(typedAndBetween.length)
    if (before.lastOrNull()?.let { it.isLetterOrDigit() || it == '\'' || it == '’' } == true) return null
    if (revision.isCompound) {
        if (isNextPicked || !body.endsAsWritten(revision.next)) return null
        return RevisionEdit(body.drop(before.length), revision.revised + revision.between + revision.next, boundary)
    }
    if (revision.joinsNext) {
        if (isNextPicked || revision.between != " " || !body.endsAsWritten(revision.next)) return null
        return RevisionEdit(body.drop(before.length), revision.revised, boundary)
    }
    revision.capitalizedNext?.let { last ->
        // Keep the spelling and both capitals in one undo. Never rewrite a word the editor changed under us.
        if (!body.endsAsWritten(revision.next) || !last.equals(revision.next, ignoreCase = true)) return null
        val gap = beforeNext.takeLast(revision.between.length)
        return RevisionEdit(body.drop(before.length), revision.revised + gap + last, boundary)
    }
    val tailStart = before.length + revision.typed.length
    return RevisionEdit(text.substring(before.length, tailStart), revision.revised, text.substring(tailStart))
}

/** Whether the revision [edit] wrote still stands right before the cursor, as [textBeforeCursor] reads. */
internal fun revisionStands(textBeforeCursor: CharSequence, edit: RevisionEdit): Boolean =
    textBeforeCursor.endsAsWritten(edit.revised + edit.tail)

/**
 * What the keyboard keeps to revise a word one word back (keyboards project, phase 6): the word finished last, the
 * revision its end allowed until the space or mark that ended it is written, and the revision written last, which the
 * strip offers back. One class for the keyboard and the development replay, so that the replay measures the keyboard's
 * own rules for when a revision is made.
 *
 * Positions are where a word starts in the editor's text, or -1 where that is not known.
 */
internal class RevisionTracker {
    /** A word finished at the keyboard: as written, where it starts, and whether it stood as typed. */
    class Finished(val text: String, val start: Int, val asTyped: Boolean, val correctedFrom: String? = null)

    /** A revision written into the field as [edit], the revised word starting at [start]. */
    class Written(val edit: RevisionEdit, val start: Int) {
        /**
         * The same revision once [last], what Space made of the word after it at the same key, is taken back: "hone
         * frpm" of `home frpm`. Null where [last] is not that word.
         */
        fun withLastTakenBack(last: AutoCorrection): Written? {
            val end = edit.tail.takeLastWhile { !it.isLetter() }
            val untilEnd = edit.tail.dropLast(end.length)
            if (!untilEnd.endsAsWritten(" ${last.inserted}")) return null
            val tail = untilEnd.dropLast(last.inserted.length) + last.replaced + end
            return Written(RevisionEdit(edit.typed, edit.revised, tail), start)
        }

        /**
         * Whether this is the capital of a name's first word that came with the last one, [last]: it goes with it as
         * well, and "New York" becomes "new york" again, or "new yprk".
         */
        fun goesWith(last: AutoCorrection): Boolean = edit.isCapitalAlone && withLastTakenBack(last) != null
    }

    var lastFinished: Finished? = null
        private set

    /** The word finished before that one, for a revision of a word two back. */
    private var finishedBefore: Finished? = null

    /** The letters before the apostrophe or hyphen of the word being typed, where all of them came from key presses. */
    private var begunAsTyped: Finished? = null

    /** The first part as it appears in the editor, even if the hyphen corrected it. */
    private var beforeHyphen: Finished? = null

    /** The revision the word that just ended allows, until the space or mark that ended it is written. */
    var pending: WordRevision? = null
        private set

    /** A fully checked revision that the next tap of Space can still settle by writing a period. */
    private var atSecondSpace: WordRevision? = null

    fun secondSpace(replacement: String, cursor: Int) {
        val revision = atSecondSpace ?: return
        atSecondSpace = null
        val end = revision.start + revision.typed.length + revision.between.length + revision.next.length
        if (revision.start < 0 || cursor != end + 1 || refused || pending != null) return
        if (revision.allowsEnding(replacement.firstOrNull())) pending = revision
    }

    /** The revision written last, until the next word ends. Volatile: the strip reads it off the main thread. */
    @Volatile
    var written: Written? = null
        private set

    /** Whether the field did not take a revision as it was sent: none is made in it again until the next one. */
    var refused: Boolean = false
        private set

    /**
     * A word ended: [word] as typed, starting at [start], now [written] in the field (the correction Space took, or
     * [word]), at [endingChar] (null for Space). [asTyped]: every letter from a key press and no correction taken.
     * [revision] is the provider's revision of the word before it, worked out with this word's suggestions.
     *
     * [correctedFromKeys] marks a silent correction of fully typed letters, the only kind that a later
     * word can automatically reverse.
     *
     * Returns that revision, kept as [pending], when it may be made: at a real end (after an apostrophe or a hyphen
     * the word may go on, and then it is not kept either), of a word that stood as typed, the very one finished before
     * at its own place, or the one before that ([WordRevision.between]), in a field that took every revision so far,
     * and not a change the user took back before ([isUndone]). This word stood as typed too, or Space corrected it to
     * the word the revision was judged by. A word picked from the strip, glided or restored never stood as typed.
     *
     * The capital of a name's first word goes with that of its last instead, whether Space has just written that one or
     * it was typed or picked, and not where the user has taken it back. How the first word came to stand there does not
     * matter: `new` was picked, `nwe` was put right, and of `mother's` the taps before the apostrophe are gone.
     */
    fun wordEnded(
        word: String,
        written: String,
        start: Int,
        asTyped: Boolean,
        endingChar: Char?,
        revision: WordRevision?,
        isUndone: (WordRevision) -> Boolean,
        correctedFromKeys: Boolean = false,
    ): WordRevision? {
        pending = null
        if (word.isNotEmpty() || endingChar != null) atSecondSpace = null
        // The taps of a word with an apostrophe in it are known only from there on.
        val isTyped = asTyped || begunAsTyped?.let { it.start == start && isMoreOf(it.text, word) } == true
        val prefix = beforeHyphen
        beforeHyphen = if (endingChar == '-' && word.isNotEmpty() && start >= 0 && (asTyped || correctedFromKeys)) {
            Finished(written, start, asTyped, correctedFrom = word.takeIf { correctedFromKeys && word != written })
        } else null
        val goesOn = endingChar != null && endingChar in WORD_GOES_ON
        begunAsTyped = if (goesOn && isTyped) Finished(word, start, asTyped = true) else null
        if (word.isEmpty() || goesOn) return null
        val last = lastFinished
        val previous = if (revision?.isCompound == true) {
            prefix?.takeIf {
                asTyped && word == written && start == it.start + it.text.length + 1 &&
                    it.start == revision.start && it.correctedFrom == revision.correctedFrom
            }
        } else if (revision != null && ' ' in revision.typed) {
            if (asTyped && word == written) typedPair(revision, start) else null
        } else if (revision == null || revision.between.isBlank()) {
            last
        } else {
            // The separate rule for the pronoun writes "I" just after this tracker records "i".
            val middle = revision.between.trim()
            finishedBefore.takeIf {
                last != null && (middle.readsAs(last.text) || last.asTyped && last.text == "i" && middle == "I")
            }
        }
        finishedBefore = last
        // A capital Space put on it (`Hus`) makes it no other word.
        val isOnlyCapitalised = written != word && written.equals(word, ignoreCase = true)
        lastFinished = Finished(
            written, start, isTyped && written == word || isOnlyCapitalised,
            correctedFrom = word.takeIf { correctedFromKeys && written != word },
        )
        // A new word has ended: the revision before it is no longer the last thing written.
        this.written = null
        if (refused || revision == null || previous == null) return null
        // Judged by another word than the one that stands there: by the slip in it, or by what Space did not write.
        if (!written.lowercase().readsAs(revision.next.lowercase())) return null
        val isAllowed = if (revision.joinsNext) {
            previous.asTyped && asTyped && previous.start >= 0 && previous.start == revision.start &&
                start == previous.start + previous.text.length + 1 && written == word
        } else if (revision.isCompound) {
            previous.asTyped || previous.correctedFrom != null
        } else if (revision.correctedFrom != null) {
            isTyped && previous.start >= 0 && previous.start == revision.start &&
                previous.correctedFrom == revision.correctedFrom && (revision.between.isBlank() || last?.asTyped == true)
        } else if (revision.isCapitalAlone) {
            written.first().isUpperCase()
        } else {
            // What Space made of this word is as good as typed.
            previous.asTyped && (isTyped || written != word)
        }
        if (!isAllowed) return null
        if (!revision.typed.readsAs(previous.text)) return null
        if (previous.start >= 0 && revision.start >= 0 && previous.start != revision.start) return null
        if (isUndone(revision)) return null
        if (!revision.allowsEnding(endingChar)) {
            if (endingChar == null) atSecondSpace = revision
            return null
        }
        return revision.also { pending = it }
    }

    /** "If only id of known" needs both "id" and "of" to come from these taps, in these exact places. */
    private fun typedPair(revision: WordRevision, start: Int): Finished? {
        val first = finishedBefore ?: return null
        val last = lastFinished ?: return null
        if (revision.between != " " || first.start < 0 || first.start != revision.start ||
            !first.asTyped || !last.asTyped || last.start != first.start + first.text.length + 1 ||
            start != last.start + last.text.length + 1
        ) return null
        return Finished(first.text + " " + last.text, first.start, asTyped = true)
    }

    private fun isMoreOf(begun: String, word: String): Boolean =
        begun.isNotEmpty() && word.startsWith(begun) && word.getOrNull(begun.length)?.let { it in WORD_GOES_ON } == true

    /** The [pending] revision, for writing now that the space or mark that ended its word stands. */
    fun takePending(): WordRevision? = pending.also { pending = null }

    /** [edit] was written for the revision of the word at [start]: offered back, and the word after it moved. */
    fun revisionWritten(edit: RevisionEdit, start: Int) {
        written = Written(edit, start)
        // A late edit of the first word can itself be disproved by the third ("your right shoe").
        finishedBefore?.let { previous ->
            if (previous.start > start && previous.start < start + edit.typed.length && start >= 0) {
                // The edit also replaced this word. The old taps no longer describe it.
                finishedBefore = null
            } else if (previous.start == start && previous.asTyped && previous.text.readsAs(edit.typed)) {
                finishedBefore = Finished(edit.revised, start, false, correctedFrom = edit.typed)
            }
        }
        moveFinished(after = start, delta = edit.revised.length - edit.typed.length)
    }

    /**
     * What Space made of the word after the revised one, [last], was taken back at the key after both changes: the
     * revision stands, and the strip goes on offering it back.
     */
    fun lastTakenBack(last: AutoCorrection) {
        written = written?.withLastTakenBack(last)
    }

    /** The field did not take a revision as it was sent: none is offered back, and none is made in it again. */
    fun fieldRefused() {
        refused = true
        pending = null
        atSecondSpace = null
        written = null
    }

    /**
     * [written] while the strip may offer it back: nothing selected ([isSelectionMode]), no new word begun
     * ([isComposingWord]), and the revised word and everything after it still right before the cursor
     * ([textBeforeCursor]), at the revised word's own place where both are known ([cursor] is -1 where it is not).
     */
    fun toRestore(
        textBeforeCursor: CharSequence,
        cursor: Int,
        isSelectionMode: Boolean,
        isComposingWord: Boolean,
    ): Written? {
        val written = written ?: return null
        if (isSelectionMode || isComposingWord || !revisionStands(textBeforeCursor, written.edit)) return null
        if (written.start >= 0 && cursor >= 0 && cursor != written.start + written.edit.restoreDeleteBefore) return null
        return written
    }

    /** [taken] was taken back from the strip: nothing left to offer, and the word after it moved back. */
    fun takenBack(taken: Written) {
        if (written === taken) written = null
        moveFinished(after = taken.start, delta = taken.edit.typed.length - taken.edit.revised.length)
    }

    /** A word was glided, or something else than a word picked: nothing to revise, and nothing to offer back. */
    fun letGo() {
        lastFinished = null
        finishedBefore = null
        begunAsTyped = null
        beforeHyphen = null
        pending = null
        atSecondSpace = null
        written = null
    }

    /** The keyboard starts on a field, or leaves one: all of it, the field's refusal included. */
    fun fieldChanged() {
        letGo()
        refused = false
    }

    /**
     * The cursor moved from [oldStart] to the range [newStart]..[newEnd]: what it left behind is let go of — moved
     * back in front of the word, or a selection opened. Only a cursor that stood at or after the word counts, as for
     * a correction (keyboards phase 4b).
     */
    fun leftBehind(oldStart: Int, newStart: Int, newEnd: Int) {
        fun behind(start: Int?) =
            start != null && start >= 0 && oldStart >= start && (newStart != newEnd || newStart < start)
        // "nno-" becoming "no-" moves the cursor back one before the hyphen goes in.
        beforeHyphen?.let {
            val shortened = it.correctedFrom != null && oldStart == it.start + it.correctedFrom.length &&
                newStart == it.start + it.text.length
            if (newStart != newEnd || newStart < oldStart && !shortened) beforeHyphen = null
        }
        if (behind(written?.start)) written = null
        if (behind(lastFinished?.start)) {
            lastFinished = null
            atSecondSpace = null
        }
    }

    /** The finished words behind the one at [after], which is now longer by [delta], move with it. */
    private fun moveFinished(after: Int, delta: Int) {
        fun Finished.moved() = if (start > after && start >= 0) Finished(text, start + delta, asTyped, correctedFrom) else this
        lastFinished = lastFinished?.moved()
        finishedBefore = finishedBefore?.moved()
    }

    companion object {
        /** The marks after which a word may go on (keyboards phase 4a), so that it has not ended there. */
        const val WORD_GOES_ON = "'’-"

        /**
         * [start] once an edit that ends at [editEnd] changed the text's length by [delta]: moved when it lies at or
         * after that end, and kept as it is when it lies before, or when either is not known.
         */
        fun shifted(start: Int, editEnd: Int, delta: Int): Int =
            if (start >= 0 && editEnd >= 0 && start >= editEnd) start + delta else start
    }
}
