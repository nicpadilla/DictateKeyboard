package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.shouldTightenSpaceBefore
import dev.patrickgold.florisboard.ime.editor.spaceTighteningSymbols
import dev.patrickgold.florisboard.ime.nlp.AutoCorrection
import dev.patrickgold.florisboard.ime.nlp.PunctuationRule
import dev.patrickgold.florisboard.ime.nlp.RevisionTracker
import dev.patrickgold.florisboard.ime.nlp.SilentChange
import dev.patrickgold.florisboard.ime.nlp.holdsNameTogether
import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import dev.patrickgold.florisboard.ime.nlp.silentChangeOf

/**
 * Typing in the translate bar: what a key makes of the bar's text besides the character it writes there, so that a
 * word ends, is corrected and is taken back in it as in the app's own field.
 *
 * [KeyboardManager] does the same for the app's field, where every edit has to be read back from an editor that may
 * have refused it. The bar's text is the keyboard's own, so here it is a plain change of that text. What decides is
 * shared: the same answers ([Help.correctionAtWordEnd]) and the same record of the taps ([TouchTrace]).
 *
 * Told of the keys, not of everything else that writes into the bar. Whatever a picked word, a dictation, a paste, an
 * Enter that sent the text or the ✕ has made of it is seen at the next key ([begin]).
 *
 * For the main thread alone.
 */
internal class BarTyping(private val help: Help) {
    /** What is asked of the rest of the keyboard: its settings, its language, and what it knows of words. */
    interface Help {
        /** [field] with the word at its cursor as the one being composed, found as in the app's field. */
        fun contentOf(field: FieldText): EditorContent

        /** Whether [next] goes on with [word] instead of ending it, as the dots of an address do. */
        fun continuesWord(word: String, next: Char): Boolean

        /** What becomes, if anything, of the composing word of [content], which [endingChar] ends, null being Space. */
        fun correctionAtWordEnd(content: EditorContent, endingChar: Char?): String?

        /** [undo] was made at a key press: the next one shows whether it was meant ([PendingUndo]). */
        fun hold(undo: AutoCorrection, isWordOpen: Boolean)

        /** Whether the language turns letters into characters of its own, and Space takes the one picked. */
        val convertsInput: Boolean

        /** Whether the language puts spaces between its words. */
        val writesSpaces: Boolean

        val punctuation: PunctuationRule

        /** Whether a space typed before a mark goes. */
        val tightensSpaces: Boolean
    }

    /** The text as the last key left it, and the cursor in it. */
    private var text = ""
    private var cursor = 0

    /** Whether Space did not write the space before the cursor but went over the one that stood behind the word. */
    private var isOverOldSpace = false

    /** What the key before changed on its own, for the backspace right after it. */
    private var atLastKey: AutoCorrection? = null

    /** The change of the word that ended last, until the next one ends. */
    private var last: AutoCorrection? = null

    private val textBefore: String get() = text.substring(0, cursor)

    private fun field() = FieldText(text, cursor)

    /** What the key before has left for the one that has just gone down: its undo, and whether its space is new. */
    private class Start(val correction: AutoCorrection?, val isOverOldSpace: Boolean)

    /**
     * A key goes down in [field]. Where that is not what the last one left, something else has written there or moved
     * the cursor, and the undo of the last key is gone.
     */
    private fun begin(field: FieldText): Start {
        if (field.text != text) {
            letGo()
        } else if (field.cursor != cursor) {
            if (field.cursor < (last?.start ?: 0)) last = null
            cursorMoved()
        }
        text = field.text
        cursor = field.cursor
        return Start(atLastKey, isOverOldSpace).also { cursorMoved() }
    }

    private fun letGo() {
        last = null
        cursorMoved()
    }

    /** The bar was closed, and nothing is kept of what was typed there. */
    fun forget() {
        text = ""
        cursor = 0
        letGo()
    }

    /** The cursor was put somewhere, be it to the same place: nothing is left to do about the key before. */
    fun cursorMoved() {
        otherKey()
        isOverOldSpace = false
    }

    /** A key was pressed that writes nothing, and with it the undo of the one before it is over. */
    fun otherKey() {
        atLastKey = null
    }

    /** Space. It ends the word before it. */
    fun space(field: FieldText): FieldText {
        begin(field)
        field.selection?.let { return typeOver(it, " ") }
        val isCorrected = endWord(null)
        when {
            isCorrected && !help.writesSpaces -> Unit
            isCorrected && text.startsWith(' ', cursor) -> stepOverSpace()
            else -> write(" ")
        }
        return field()
    }

    /** Whether [this] reads [char] at [index]. */
    private fun String.startsWith(char: Char, index: Int) = getOrNull(index) == char

    private fun stepOverSpace() {
        cursor++
        isOverOldSpace = true
    }

    /** [typed], written by a key: a letter goes on with its word, and most marks end it. */
    fun type(field: FieldText, typed: String): FieldText {
        val start = begin(field)
        field.selection?.let { return typeOver(it, typed) }
        val codePoint = typed.codePointAt(0)
        val isDigit = Character.isDigit(codePoint)
        if (isDigit || Character.isAlphabetic(codePoint)) {
            putBackInsideName(start.correction, typed)
            goOnWithWord(typed, isExact = isDigit)
            return field()
        }
        val word = wordBefore()
        if (help.continuesWord(word, typed[0]) || word.isNotEmpty() && holdsNameTogether(typed)) {
            goOnWithWord(typed, isExact = true)
            return field()
        }
        val isBehindCorrection = last?.boundaryBefore(textBefore, cursor) == " "
        val isCorrected = endWord(typed[0].takeUnless { it == ' ' })
        if (isSpaceTakenBy(typed, isBehindCorrection)) takeOutSpace(start)
        write(typed)
        if (isCorrected) {
            fun AutoCorrection.withEnding() = copy(ending = textBefore.substringAfterLast(inserted, ""))
            atLastKey = atLastKey?.withEnding()
            last = last?.withEnding()
        }
        return field()
    }

    private fun wordBefore(): String = help.contentOf(field()).composingText

    /** Records the tap behind [typed] and writes it; [isExact] where its place on the keyboard tells nothing. */
    private fun goOnWithWord(typed: String, isExact: Boolean) {
        if (isExact) TouchTrace.markPendingExact()
        TouchTrace.goOnFrom(wordBefore())
        TouchTrace.commit(typed)
        write(typed)
    }

    /**
     * Whether the space before the cursor goes when [mark] is written behind it: where it ended a corrected word
     * ([isBehindCorrection]), or the user wants that for every mark.
     */
    private fun isSpaceTakenBy(mark: String, isBehindCorrection: Boolean): Boolean {
        val rule = help.punctuation
        return textBefore.endsWith(' ') && shouldTightenSpaceBefore(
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
    private fun takeOutSpace(start: Start) {
        if (start.isOverOldSpace) cursor-- else write("", deleteBefore = 1)
    }

    /** A line break. It corrects only what was just typed, as in the app's field ([mayCorrectAtEnter]). */
    fun breakLine(field: FieldText): FieldText {
        begin(field)
        field.selection?.let { return typeOver(it, "\n") }
        if (!help.convertsInput && TouchTrace.wasFullyTyped(wordBefore())) endWord('\n')
        TouchTrace.reset()
        write("\n")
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
        if (!byWord && undoCorrection(start) || cursor == 0) return field()
        if (byWord) {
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
    }

    /** What was marked is deleted by the [typed] text, and no word ends or goes on there. */
    private fun typeOver(selection: IntRange, typed: String): FieldText {
        text = text.removeRange(selection.first, selection.last)
        cursor = selection.first
        letGo()
        TouchTrace.goOnFrom("")
        if (typed[0].isLetterOrDigit()) TouchTrace.commit(typed)
        write(typed)
        return field()
    }

    /** Writes [new] over the last [deleteBefore] characters before the cursor; what stands behind it moves along. */
    private fun write(new: String, deleteBefore: Int = 0) {
        text = text.replaceRange(cursor - deleteBefore, cursor, new)
        cursor += new.length - deleteBefore
    }

    /**
     * The word before the cursor ends at [endingChar], or at Space where that is null: it is corrected or stays. True
     * when it was corrected.
     */
    private fun endWord(endingChar: Char?): Boolean {
        val word = wordBefore()
        val corrected = if (word.isNotEmpty()) help.correctionAtWordEnd(help.contentOf(field()), endingChar) else null
        last = null
        if (corrected != null) {
            correct(word, corrected)
        }
        val goesOn = endingChar != null && endingChar in RevisionTracker.WORD_GOES_ON
        if (goesOn) TouchTrace.reset() else TouchTrace.wordEnded()
        return corrected != null
    }

    private fun correct(word: String, corrected: String) {
        if (corrected == word) return
        val change = if (help.convertsInput) SilentChange.CONVERSION else silentChangeOf(word, corrected)
        val correction = AutoCorrection(corrected, replaced = word, change, start = cursor - word.length)
        write(corrected, deleteBefore = word.length)
        atLastKey = correction
        last = correction
    }

    /** [old] at [at], in front of the cursor, becomes [new]. */
    private fun rewrite(at: Int, old: String, new: String) {
        text = text.replaceRange(at, at + old.length, new)
        cursor += new.length - old.length
    }

    private fun undoCorrection(start: Start): Boolean {
        val correction = start.correction ?: return false
        val boundary = correction.boundaryBefore(textBefore, cursor) ?: return false
        val isSpaceTaken = boundary == " "
        takeBack(correction, boundary, isWordOpen = isSpaceTaken)
        if (isSpaceTaken) takeOutSpace(start)
        return true
    }

    /** Puts back the word [correction] replaced, with [boundary] behind it. */
    private fun takeBack(correction: AutoCorrection, boundary: String, isWordOpen: Boolean) {
        last = null
        rewrite(cursor - boundary.length - correction.inserted.length, correction.inserted, correction.replaced)
        TouchTrace.reset()
        help.hold(correction, isWordOpen)
    }

    /** The full stop or colon behind [correction]'s word ended no word but holds a name together, as [next] shows. */
    private fun putBackInsideName(correction: AutoCorrection?, next: String) {
        if (correction == null || correction.change == SilentChange.CONVERSION) return
        val boundary = correction.boundaryBefore(textBefore, cursor) ?: return
        if (!holdsNameTogether(boundary, next)) return
        rewrite(cursor - boundary.length - correction.inserted.length, correction.inserted, correction.replaced)
        last = null
    }
}
