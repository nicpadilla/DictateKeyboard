package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.editor.isInFrontOfAnotherWord
import dev.patrickgold.florisboard.ime.editor.materializedSpaceSurvives
import dev.patrickgold.florisboard.ime.editor.shouldTightenSpaceBefore
import dev.patrickgold.florisboard.ime.editor.spaceTighteningSymbols
import dev.patrickgold.florisboard.ime.editor.standsApartFromWord
import dev.patrickgold.florisboard.ime.editor.wordTailLength
import dev.patrickgold.florisboard.ime.nlp.AutoCorrection
import dev.patrickgold.florisboard.ime.nlp.CompoundPrefix
import dev.patrickgold.florisboard.ime.nlp.PunctuationRule
import dev.patrickgold.florisboard.ime.nlp.RecentCorrections
import dev.patrickgold.florisboard.ime.nlp.RestoreSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.RevisionEdit
import dev.patrickgold.florisboard.ime.nlp.RevisionTracker
import dev.patrickgold.florisboard.ime.nlp.SilentChange
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.ime.nlp.beginsAddress
import dev.patrickgold.florisboard.ime.nlp.holdsNameTogether
import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import dev.patrickgold.florisboard.ime.nlp.nameBefore
import dev.patrickgold.florisboard.ime.nlp.revisionEdit
import dev.patrickgold.florisboard.ime.nlp.revisionStands
import dev.patrickgold.florisboard.ime.nlp.silentChangeOf
import dev.patrickgold.florisboard.ime.nlp.takenOutOf
import dev.patrickgold.florisboard.ime.text.composing.Composer

/**
 * Typing in the translate bar: what a key makes of the bar's text besides the character it writes there, so that a
 * word ends, is corrected and is taken back in it as in the app's own field.
 *
 * [KeyboardManager] does the same for the app's field, where every edit has to be read back from an editor that may
 * have refused it. The bar's text is the keyboard's own, so here it is a plain change of that text. What decides is
 * shared: the same answers ([Help.answerAtWordEnd]), the same record of the taps ([TouchTrace]) and the same rules of
 * what can be revised or taken back ([RevisionTracker], [RecentCorrections]).
 *
 * Told of the keys, not of everything else that writes into the bar. Whatever a dictation, a paste, an Enter that sent
 * the text or the ✕ has made of it is seen at the next key ([begin]).
 *
 * For the main thread, but for [offersBack] and [staysAsTyped], which the strip asks from another one.
 */
internal class BarTyping(private val help: Help) {
    /** What is asked of the rest of the keyboard: its settings, its language, and what it knows of words. */
    interface Help {
        /** [field] with the word at its cursor as the one being composed, found as in the app's field. */
        fun contentOf(field: FieldText): EditorContent

        /** Whether [next] goes on with [word] instead of ending it, as the dots of an address do. */
        fun continuesWord(word: String, next: Char): Boolean

        val composer: Composer

        /** What becomes of the composing word of [content], which [endingChar] ends, null being Space. */
        fun answerAtWordEnd(content: EditorContent, endingChar: Char?): Answer

        /** The capital the language insists on for [word] behind [before], or null. */
        fun capitalOf(word: String, before: String): String?

        /** What a picked word, the composing one of [content], shows the word before it to be. */
        fun revisionBeforePicked(content: EditorContent): WordRevision?

        fun isUndoneRevision(revision: WordRevision): Boolean

        /** [picked] was taken from the strip while [typed] stood at the cursor. */
        fun notePicked(typed: String, picked: String, compound: CompoundPrefix?)

        /** [undo] was made at a key press: the next one shows whether it was meant ([PendingUndo]). */
        fun hold(undo: AutoCorrection, isWordOpen: Boolean)

        /** [undo] was meant. */
        fun confirm(undo: AutoCorrection)

        /** Whether the language turns letters into characters of its own, and Space takes the one picked. */
        val convertsInput: Boolean

        /** Whether the language puts spaces between its words. */
        val writesSpaces: Boolean

        val punctuation: PunctuationRule

        /** Whether a space typed before a mark goes. */
        val tightensSpaces: Boolean

        /** Whether a backspace right after a glide deletes the whole word. */
        val deletesGlidesWhole: Boolean
    }

    /**
     * What a finished word becomes: [corrected], or null where it stays, one of its readings, the [others] being the
     * next best. [revision] is what it shows the word before it to be.
     */
    class Answer(
        val corrected: String? = null,
        val others: List<SuggestionCandidate> = emptyList(),
        val revision: WordRevision? = null,
    )

    /** The space between the word before the cursor and the next one, where it was not the user who typed it. */
    private enum class Ahead {
        /** There is none, or the user's own. */
        NONE,

        /** Written behind a picked word. */
        WRITTEN,

        /** It stood behind the word already, and the cursor went over it. */
        STOOD,

        /** Not there, but the next word gets one: a mark or a line break follows the picked word. */
        PROMISED,

        /** The same behind a glided word, which Space ends but leaves as it is. */
        GLIDED,
    }

    /** The text as the last key left it, and the cursor in it. */
    private var text = ""
    private var cursor = 0

    private var ahead = Ahead.NONE

    /** What the key before changed on its own, for the backspace right after it. */
    private var atLastKey: AutoCorrection? = null
    private var isRevisionAtLastKey = false

    /** The change of the word that ended last, until the next one ends. Volatile: the strip reads it. */
    @Volatile
    private var last: AutoCorrection? = null

    private val recent = RecentCorrections()
    private val revisions = RevisionTracker()

    private val textBefore: String get() = text.substring(0, cursor)

    private fun field() = FieldText(text, cursor)

    /** What was there for the key that has just gone down: the undo of the one before it, and the space ahead. */
    private class Start(val correction: AutoCorrection?, val isRevision: Boolean, val ahead: Ahead)

    /**
     * A key goes down in [field]. Where that is not what the last one left, something else has written there or moved
     * the cursor: the undo of the last key is gone then, and what was changed earlier is found again where it stands.
     */
    private fun begin(field: FieldText): Start {
        if (field.text != text) {
            follow(field.text)
            letGo()
        } else if (field.cursor != cursor) {
            if (field.cursor < (last?.start ?: 0)) last = null
            revisions.leftBehind(cursor, field.cursor, field.cursor)
            cursorMoved()
        }
        text = field.text
        cursor = field.cursor
        return Start(atLastKey, isRevisionAtLastKey, ahead).also { cursorMoved() }
    }

    /** The text became [new] by other hands. An empty one was sent or thrown away, with all that was changed in it. */
    private fun follow(new: String) {
        if (new.isEmpty()) return recent.clear()
        val same = new.commonPrefixWith(text).length
        val sameAfter = new.substring(same).commonSuffixWith(text.substring(same)).length
        recent.deleted(text.length - sameAfter, same, leavesEmpty = false)
        recent.moved(same, new.length - sameAfter - same)
    }

    private fun letGo() {
        last = null
        revisions.letGo()
        cursorMoved()
    }

    /** The bar was closed, and nothing is kept of what was typed there. */
    fun forget() {
        text = ""
        cursor = 0
        recent.clear()
        letGo()
    }

    /** The cursor was put somewhere, be it to the same place: nothing is left to do about the key before. */
    fun cursorMoved() {
        otherKey()
        ahead = Ahead.NONE
    }

    /** A key was pressed that writes nothing, and with it the undo of the one before it is over. */
    fun otherKey() {
        atLastKey = null
        isRevisionAtLastKey = false
    }

    /**
     * Space. It ends the word before it, and of the space behind a picked word it is the same one. [second] is what the
     * user has set two taps in a row to write, where this is the second.
     */
    fun space(field: FieldText, second: String? = null): FieldText {
        val start = begin(field)
        field.selection?.let { return typeOver(it, " ") }
        val isPicked = start.correction == null
        if (isPicked && (start.ahead == Ahead.WRITTEN || start.ahead == Ahead.STOOD)) {
            last = null
            return field()
        }
        val isCorrected = endWord(null, start, writesCapital = true)
        val terminators = help.punctuation.symbolsTerminatingSentence
        when {
            isCorrected && !help.writesSpaces -> Unit
            isCorrected && text.startsWith(' ', cursor) -> stepOverSpace()
            second != null && DoubleSpace.triggersOn(textBefore.takeLast(2), terminators) -> {
                revisions.secondSpace(second, cursor)
                write(second, 1)
            }
            else -> write(" ")
        }
        revise()
        return field()
    }

    /** Whether [this] reads [char] at [index]. */
    private fun String.startsWith(char: Char, index: Int) = getOrNull(index) == char

    private fun stepOverSpace() {
        cursor++
        ahead = Ahead.STOOD
    }

    /** [typed], written by a key: a letter goes on with its word, and most marks end it. */
    fun type(field: FieldText, typed: String): FieldText {
        val start = begin(field)
        field.selection?.let { return typeOver(it, typed) }
        val codePoint = typed.codePointAt(0)
        val isDigit = Character.isDigit(codePoint)
        if (isDigit || Character.isAlphabetic(codePoint)) {
            putBackInsideName(start.correction, typed)
            putBackInsideAddress(typed)
            writePromised(start.ahead, typed)
            goOnWithWord(typed, isExact = isDigit)
            return field()
        }
        putBackInsideAddress(typed)
        val word = wordBefore(start)
        if (help.continuesWord(word, typed[0]) || word.isNotEmpty() && holdsNameTogether(typed)) {
            goOnWithWord(typed, isExact = true)
            return field()
        }
        val isBehindCorrection = last?.boundaryBefore(textBefore, cursor) == " "
        val isCorrected = endWord(typed[0].takeUnless { it == ' ' }, start)
        writePromised(start.ahead, typed)
        if (isSpaceTakenBy(typed, start.ahead, isBehindCorrection)) takeOutSpace(start.ahead)
        compose(typed)
        if (isCorrected) {
            fun AutoCorrection.withEnding() = copy(ending = textBefore.substringAfterLast(inserted, ""))
            atLastKey = atLastKey?.withEnding()
            last = last?.withEnding()
        }
        revise()
        return field()
    }

    /** The word before the cursor, unless it is finished and only the space behind it is still to come. */
    private fun wordBefore(start: Start): String =
        if (start.ahead == Ahead.PROMISED) "" else help.contentOf(field()).composingText

    /** Records the tap behind [typed] and writes it; [isExact] where its place on the keyboard tells nothing. */
    private fun goOnWithWord(typed: String, isExact: Boolean) {
        if (isExact) TouchTrace.markPendingExact()
        TouchTrace.goOnFrom(help.contentOf(field()).composingText)
        TouchTrace.commit(typed)
        compose(typed)
    }

    /** Writes [typed] as the language wants it, in one letter with those before it where they make one. */
    private fun compose(typed: String) {
        val (replaced, composed) = help.composer.actionsAt(textBefore, typed)
        write(composed, deleteBefore = replaced)
    }

    /** Writes the space that is owed to the word before the cursor, where [next] is to stand apart from it. */
    private fun writePromised(ahead: Ahead, next: String) {
        if (ahead != Ahead.PROMISED && ahead != Ahead.GLIDED || !help.writesSpaces) return
        val end = textBefore.lastOrNull() ?: return
        val rule = help.punctuation
        if (!end.isLetterOrDigit() && end !in rule.symbolsPrecedingPhantomSpace) return
        if (standsApartFromWord(next, textBefore, rule)) write(" ")
    }

    /**
     * Whether the space before the cursor goes when [mark] is written behind it: one the keyboard has put there by the
     * rule it was put there, and the user's own where it ended a corrected word ([isBehindCorrection]) or the user
     * wants that for every mark.
     */
    private fun isSpaceTakenBy(mark: String, ahead: Ahead, isBehindCorrection: Boolean): Boolean {
        val rule = help.punctuation
        if (!textBefore.endsWith(' ')) return false
        if (ahead == Ahead.WRITTEN || ahead == Ahead.STOOD) return !materializedSpaceSurvives(mark, textBefore, rule)
        return shouldTightenSpaceBefore(
            char = mark,
            textBefore = textBefore.takeLast(2),
            tighteningSymbols = spaceTighteningSymbols(
                symbolsTighteningSpace = rule.symbolsTighteningSpace,
                symbolsPrecedingAutoSpace = rule.symbolsPrecedingAutoSpace,
                switchedOn = help.tightensSpaces,
                spaceConfirmedCorrection = isBehindCorrection,
            ),
        )
    }

    /** Takes the space before the cursor out again, or goes back over it where it stood there before. */
    private fun takeOutSpace(ahead: Ahead) {
        if (ahead == Ahead.STOOD) cursor-- else write("", deleteBefore = 1)
    }

    /** A line break. It corrects only what was just typed, as in the app's field ([mayCorrectAtEnter]). */
    fun breakLine(field: FieldText): FieldText {
        val start = begin(field)
        field.selection?.let { return typeOver(it, "\n") }
        val typed = !help.convertsInput && TouchTrace.wasFullyTyped(wordBefore(start))
        if (typed) endWord('\n', start, writesCapital = true)
        TouchTrace.reset()
        if (textBefore.endsWith(' ') && start.ahead != Ahead.NONE) takeOutSpace(start.ahead)
        write("\n")
        if (typed) revise()
        return field()
    }

    /**
     * Backspace, or with [byWord] the key that deletes a word. Backspace first takes back what the key before has
     * changed, and the space that key wrote goes with it: the word stands open again, to be gone on with.
     */
    fun delete(field: FieldText, byWord: Boolean = false): FieldText {
        val start = begin(field)
        field.selection?.let { marked ->
            deleteText(marked.first, marked.last)
            TouchTrace.reset()
            return field()
        }
        if (!byWord && (undoRevision(start) || undoCorrection(start)) || cursor == 0) return field()
        if (byWord || start.ahead == Ahead.GLIDED && help.deletesGlidesWhole) {
            deleteText(textBefore.trimEnd().dropLastWhile { !it.isWhitespace() }.length, cursor)
            TouchTrace.reset()
        } else {
            deleteText(text.offsetByCodePoints(cursor, -1), cursor)
            TouchTrace.pop()
        }
        return field()
    }

    private fun deleteText(from: Int, to: Int) {
        text = text.removeRange(from, to)
        cursor = from
        recent.deleted(to, from, leavesEmpty = text.isEmpty())
    }

    /** What was marked is deleted by the [typed] text, and no word ends or goes on there. */
    private fun typeOver(selection: IntRange, typed: String): FieldText {
        text = text.removeRange(selection.first, selection.last)
        cursor = selection.first
        recent.deleted(selection.last, selection.first, leavesEmpty = false)
        letGo()
        TouchTrace.goOnFrom("")
        if (typed[0].isLetterOrDigit()) TouchTrace.commit(typed)
        write(typed)
        return field()
    }

    /**
     * [picked] was taken from the strip: it replaces the word at the cursor, all of it, and a space follows. Of a word
     * being written in front of another only the letters before the cursor are replaced. An emoji is not [isWord].
     */
    fun pick(field: FieldText, picked: String, isWord: Boolean): FieldText {
        begin(field)
        last = null
        if (!isWord) revisions.letGo()
        field.selection?.let { return typeOver(it, picked) }
        val content = help.contentOf(field)
        val word = content.composingText
        if (isWord && word.isNotEmpty()) help.notePicked(word, picked, CompoundPrefix.before(textBefore, word))
        val isWhole = word.isNotEmpty() && !content.isInFrontOfAnotherWord()
        val tail = if (isWhole) wordTailLength(text.substring(cursor)) else 0
        cursor += tail
        TouchTrace.reset()
        write(picked, deleteBefore = word.length + tail)
        val end = cursor
        when {
            !help.writesSpaces -> Unit
            text.startsWith(' ', cursor) -> stepOverSpace()
            text.getOrNull(cursor)?.isLetterOrDigit() != false -> {
                write(" ")
                ahead = Ahead.WRITTEN
            }
            else -> ahead = Ahead.PROMISED
        }
        if (isWord) endPickedWord(picked, end)
        return field()
    }

    /** The picked word up to [end] is finished, and may be the first or the last of a name of two. */
    private fun endPickedWord(picked: String, end: Int) {
        val word = EditorRange(end - picked.length, end)
        val revision = if (picked.first().isUpperCase()) {
            help.revisionBeforePicked(
                EditorContent(text.substring(0, end), offset = 0, EditorRange.cursor(end), word, word),
            )
        } else {
            null
        }
        revisions.wordEnded(
            word = picked,
            written = picked,
            start = word.start,
            asTyped = false,
            endingChar = null,
            revision = revision,
            isUndone = help::isUndoneRevision,
        )
        revise(isNextPicked = true)
    }

    /** A glided [word]. The next one is written behind a space. */
    fun glide(field: FieldText, word: String): FieldText {
        begin(field)
        last = null
        revisions.letGo()
        TouchTrace.reset()
        field.selection?.let { return typeOver(it, word) }
        write(if (textBefore.lastOrNull()?.isWhitespace() != false) word else " $word")
        ahead = Ahead.GLIDED
        return field()
    }

    /** Writes [new] over the last [deleteBefore] characters before the cursor; what stands behind it moves along. */
    private fun write(new: String, deleteBefore: Int = 0) {
        val end = cursor
        text = text.replaceRange(end - deleteBefore, end, new)
        cursor += new.length - deleteBefore
        recent.moved(end, cursor - end)
    }

    /**
     * The word before the cursor ends at [endingChar], or at Space where that is null: it is corrected, or gets its
     * capital, or stays for what the user has said of it before. True when it was corrected.
     */
    private fun endWord(endingChar: Char?, start: Start, writesCapital: Boolean = false): Boolean {
        val word = wordBefore(start)
        val at = if (word.isEmpty()) -1 else cursor - word.length
        val goesOn = endingChar != null && endingChar in RevisionTracker.WORD_GOES_ON
        val stays = recent.staysAsTyped(word, at)
        val typedAgain = if (goesOn) null else recent.wordEnded(word, at)
        val isAsked = word.isNotEmpty() && start.ahead != Ahead.GLIDED
        val answer = if (isAsked) help.answerAtWordEnd(help.contentOf(field()), endingChar) else Answer()
        val corrected = answer.corrected.takeUnless { stays }
        revisions.wordEnded(
            word = word,
            written = corrected ?: word,
            start = at,
            asTyped = corrected == null && TouchTrace.wasFullyTyped(word),
            endingChar = endingChar,
            revision = answer.revision,
            correctedFromKeys = corrected != null && TouchTrace.wasFullyTyped(word),
            isUndone = help::isUndoneRevision,
        )
        last = null
        if (corrected != null) {
            correct(word, corrected, answer.others)
        } else if (typedAgain != null) {
            help.confirm(typedAgain)
        } else if (writesCapital && !stays && word.isNotEmpty()) {
            help.capitalOf(word, textBefore.dropLast(word.length))?.let { capital ->
                change(AutoCorrection(capital, replaced = word, SilentChange.CAPITAL, at))
            }
        }
        if (goesOn) TouchTrace.wordContinues(word, endingChar) else TouchTrace.wordEnded(corrected)
        return corrected != null
    }

    private fun correct(word: String, corrected: String, others: List<SuggestionCandidate>) {
        if (corrected == word) return
        val change = if (help.convertsInput) SilentChange.CONVERSION else silentChangeOf(word, corrected)
        val correction = AutoCorrection(
            corrected, replaced = word, change, start = cursor - word.length,
            compound = CompoundPrefix.before(textBefore, word),
        )
        if (change != SilentChange.CONVERSION) {
            recent.noted(correction, textBefore.dropLast(word.length), atEndOfText = cursor == text.length, others)
        }
        change(correction)
    }

    private fun change(correction: AutoCorrection) {
        write(correction.inserted, deleteBefore = correction.replaced.length)
        atLastKey = correction
        last = correction
    }

    /** Writes the revision the word that has just ended allowed, now that what ended it stands. */
    private fun revise(isNextPicked: Boolean = false) {
        val revision = revisions.takePending() ?: return
        val edit = revisionEdit(textBefore, revision, isNextPicked) ?: return
        val at = cursor - edit.deleteBefore
        val correction = asCorrection(edit, at)
        rewrite(at, edit.typed, edit.revised)
        revisions.revisionWritten(edit, at)
        recent.noted(correction, text.substring(0, at), atEndOfText = false, textBehind = edit.tail.length)
        moveBehind(at + edit.typed.length, edit.revised.length - edit.typed.length)
        isRevisionAtLastKey = true
    }

    private fun asCorrection(edit: RevisionEdit, at: Int) = AutoCorrection(
        inserted = edit.revised,
        replaced = edit.typed,
        change = silentChangeOf(edit.typed, edit.revised),
        start = at,
    )

    /** [old] at [at], in front of the cursor, becomes [new]. */
    private fun rewrite(at: Int, old: String, new: String) {
        text = text.replaceRange(at, at + old.length, new)
        cursor += new.length - old.length
    }

    /** The text from [end] on has moved by [delta], and the changes in it with it. */
    private fun moveBehind(end: Int, delta: Int) {
        fun AutoCorrection.moved() = copy(start = RevisionTracker.shifted(start, end, delta))
        atLastKey = atLastKey?.moved()
        last = last?.moved()
        recent.moved(end, delta)
    }

    /** The word [correction] replaced stands again; [byUser], it is not changed again there. */
    private fun forget(correction: AutoCorrection, byUser: Boolean = true, lastOfName: AutoCorrection? = null) {
        if (byUser && correction.change != SilentChange.CONVERSION) {
            recent.takenBack(correction, lastOfName)
        } else {
            recent.forget(correction)
        }
        moveBehind(
            correction.start + correction.inserted.length,
            correction.replaced.length - correction.inserted.length,
        )
    }

    /** Takes back the revision the key before made, unless that key has corrected the word at the cursor as well. */
    private fun undoRevision(start: Start): Boolean {
        if (!start.isRevision || start.correction?.change == SilentChange.CORRECTION) return false
        val written = revisionToRestore(help.contentOf(field())) ?: return false
        takeBack(written)
        help.hold(asCorrection(written.edit, written.start), isWordOpen = false)
        return true
    }

    private fun takeBack(written: RevisionTracker.Written, lastOfName: AutoCorrection? = null) {
        rewrite(written.start, written.edit.revised, written.edit.typed)
        revisions.takenBack(written)
        forget(asCorrection(written.edit, written.start), lastOfName = lastOfName)
    }

    private fun undoCorrection(start: Start): Boolean {
        val correction = start.correction ?: return false
        val boundary = correction.boundaryBefore(textBefore, cursor) ?: return false
        val isSpaceTaken = boundary == " "
        takeBack(correction, boundary, isWordOpen = isSpaceTaken)
        if (isSpaceTaken) takeOutSpace(start.ahead)
        return true
    }

    /**
     * Puts back the word [correction] replaced, with [boundary] behind it, and with it the capital the same key gave
     * the first word of the name it is the last of.
     */
    private fun takeBack(correction: AutoCorrection, boundary: String, isWordOpen: Boolean) {
        val firstOfName = revisions.written?.takeIf { it.goesWith(correction) }
        last = null
        rewrite(cursor - boundary.length - correction.inserted.length, correction.inserted, correction.replaced)
        TouchTrace.reset()
        forget(correction)
        help.hold(correction, isWordOpen)
        revisions.lastTakenBack(correction)
        if (firstOfName == null) return
        revisions.written?.takeIf { revisionStands(textBefore, it.edit) }?.let { takeBack(it, correction) }
    }

    /** The full stop or colon behind [correction]'s word ended no word but holds a name together, as [next] shows. */
    private fun putBackInsideName(correction: AutoCorrection?, next: String) {
        if (correction == null || correction.change == SilentChange.CONVERSION) return
        val boundary = correction.boundaryBefore(textBefore, cursor) ?: return
        if (!holdsNameTogether(boundary, next)) return
        rewrite(cursor - boundary.length - correction.inserted.length, correction.inserted, correction.replaced)
        last = null
        forget(correction, byUser = false)
    }

    /** What was corrected further up in the name before the cursor is put back where [next] makes an address of it. */
    private fun putBackInsideAddress(next: String) {
        if (recent.isEmpty) return
        val name = nameBefore(textBefore)
        if (!beginsAddress(name, next)) return
        val at = cursor - name.length
        val corrections = recent.within(name, at).ifEmpty { return }
        rewrite(at, name, corrections.takenOutOf(name, at))
        last = null
        corrections.forEach { forget(it, byUser = false) }
    }

    private fun revisionToRestore(content: EditorContent): RevisionTracker.Written? = revisions.toRestore(
        textBeforeCursor = content.textBeforeSelection,
        cursor = content.localSelection.start,
        isSelectionMode = content.localSelection.isSelectionMode,
        isComposingWord = content.currentWordText.isNotEmpty(),
    )?.takeUnless { written -> last?.let(written::goesWith) == true }

    private fun lastToRestore(content: EditorContent): AutoCorrection? = last?.takeIf {
        it.change == SilentChange.CORRECTION && content.currentWordText.isEmpty() &&
            it.boundaryBefore(content.textBeforeSelection, content.localSelection.start) != null
    }

    private fun recentToRestore(content: EditorContent): RecentCorrections.Found? {
        if (recent.isEmpty || TouchTrace.wasFullyTyped(content.currentWordText)) return null
        return recent.find(
            textBefore = content.textBeforeSelection,
            selected = content.selectedText,
            textAfter = content.textAfterSelection,
            start = content.localSelection.start,
        )
    }

    /** What the strip is to offer first at the cursor of [content], as [KeyboardManager.restoreCandidates] does. */
    fun offersBack(content: EditorContent): List<SuggestionCandidate> {
        val revised = revisionToRestore(content)?.edit?.takeUnless { it.isCapitalAlone }
        val typed = listOfNotNull(revised?.typed, lastToRestore(content)?.replaced)
        if (typed.isNotEmpty()) return typed.distinct().map(::RestoreSuggestionCandidate)
        val found = recentToRestore(content) ?: return emptyList()
        return listOf(RestoreSuggestionCandidate(found.entry.correction.replaced)) + found.others
    }

    /** Whether the composing word of [content] is one the user has put back, or typed again as it was. */
    fun staysAsTyped(content: EditorContent): Boolean =
        content.localComposing.isValid && recent.staysAsTyped(content.composingText, content.localComposing.start)

    /** The tap on [typed], which the strip offered back ([offersBack]). What ended the word stays. */
    fun takeBackFromStrip(field: FieldText, typed: String): FieldText {
        begin(field)
        if (field.selection != null) return field
        val content = help.contentOf(field)
        val revision = revisionToRestore(content)?.takeIf { it.edit.typed == typed }
        val correction = lastToRestore(content)?.takeIf { it.replaced == typed }
        val earlier = recentToRestore(content)?.takeIf { it.entry.correction.replaced == typed }
        when {
            revision != null -> {
                takeBack(revision)
                help.confirm(asCorrection(revision.edit, revision.start))
            }
            correction != null -> {
                takeBack(correction, correction.boundaryBefore(textBefore, cursor).orEmpty(), isWordOpen = false)
            }
            earlier != null -> {
                val found = earlier.entry.correction
                val at = cursor - earlier.behindCursor
                text = text.replaceRange(at, at + found.inserted.length, found.replaced)
                cursor = at + found.replaced.length
                letGo()
                TouchTrace.reset()
                forget(found)
                help.confirm(found)
            }
        }
        return field()
    }
}
