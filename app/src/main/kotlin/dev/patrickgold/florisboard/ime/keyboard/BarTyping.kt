package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.isInFrontOfAnotherWord
import dev.patrickgold.florisboard.ime.editor.materializedSpaceSurvives
import dev.patrickgold.florisboard.ime.editor.shouldTightenSpaceBefore
import dev.patrickgold.florisboard.ime.editor.spaceTighteningSymbols
import dev.patrickgold.florisboard.ime.editor.standsApartFromWord
import dev.patrickgold.florisboard.ime.editor.wordTailLength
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
 * Told of the keys, not of everything else that writes into the bar. Whatever a dictation, a paste, an Enter that sent
 * the text or the ✕ has made of it is seen at the next key ([begin]).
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

        /** [picked] was taken from the strip while [typed] stood at the cursor. */
        fun notePicked(typed: String, picked: String)

        /** [undo] was made at a key press: the next one shows whether it was meant ([PendingUndo]). */
        fun hold(undo: AutoCorrection, isWordOpen: Boolean)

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

    /** The change of the word that ended last, until the next one ends. */
    private var last: AutoCorrection? = null

    private val textBefore: String get() = text.substring(0, cursor)

    private fun field() = FieldText(text, cursor)

    /** What was there for the key that has just gone down: the undo of the one before it, and the space ahead. */
    private class Start(val correction: AutoCorrection?, val ahead: Ahead)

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
        return Start(atLastKey, ahead).also { cursorMoved() }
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
        ahead = Ahead.NONE
    }

    /** A key was pressed that writes nothing, and with it the undo of the one before it is over. */
    fun otherKey() {
        atLastKey = null
    }

    /** Space. It ends the word before it, and of the space behind a picked word it is the same one. */
    fun space(field: FieldText): FieldText {
        val start = begin(field)
        field.selection?.let { return typeOver(it, " ") }
        val isPicked = start.correction == null
        if (isPicked && (start.ahead == Ahead.WRITTEN || start.ahead == Ahead.STOOD)) {
            last = null
            return field()
        }
        val isCorrected = endWord(null, start)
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
            writePromised(start.ahead, typed)
            goOnWithWord(typed, isExact = isDigit)
            return field()
        }
        val word = wordBefore(start)
        if (help.continuesWord(word, typed[0]) || word.isNotEmpty() && holdsNameTogether(typed)) {
            goOnWithWord(typed, isExact = true)
            return field()
        }
        val isBehindCorrection = last?.boundaryBefore(textBefore, cursor) == " "
        val isCorrected = endWord(typed[0].takeUnless { it == ' ' }, start)
        writePromised(start.ahead, typed)
        if (isSpaceTakenBy(typed, start.ahead, isBehindCorrection)) takeOutSpace(start.ahead)
        write(typed)
        if (isCorrected) {
            fun AutoCorrection.withEnding() = copy(ending = textBefore.substringAfterLast(inserted, ""))
            atLastKey = atLastKey?.withEnding()
            last = last?.withEnding()
        }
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
        write(typed)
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
        if (!help.convertsInput && TouchTrace.wasFullyTyped(wordBefore(start))) {
            endWord('\n', start)
        }
        TouchTrace.reset()
        if (textBefore.endsWith(' ') && start.ahead != Ahead.NONE) takeOutSpace(start.ahead)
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

    /**
     * [picked] was taken from the strip: it replaces the word at the cursor, all of it, and a space follows. Of a word
     * being written in front of another only the letters before the cursor are replaced. An emoji is not [isWord].
     */
    fun pick(field: FieldText, picked: String, isWord: Boolean): FieldText {
        begin(field)
        last = null
        field.selection?.let { return typeOver(it, picked) }
        val content = help.contentOf(field)
        val word = content.composingText
        if (isWord && word.isNotEmpty()) help.notePicked(word, picked)
        val isWhole = word.isNotEmpty() && !content.isInFrontOfAnotherWord()
        val tail = if (isWhole) wordTailLength(text.substring(cursor)) else 0
        cursor += tail
        TouchTrace.reset()
        write(picked, deleteBefore = word.length + tail)
        when {
            !help.writesSpaces -> Unit
            text.startsWith(' ', cursor) -> stepOverSpace()
            text.getOrNull(cursor)?.isLetterOrDigit() != false -> {
                write(" ")
                ahead = Ahead.WRITTEN
            }
            else -> ahead = Ahead.PROMISED
        }
        return field()
    }

    /** A glided [word]. The next one is written behind a space. */
    fun glide(field: FieldText, word: String): FieldText {
        begin(field)
        last = null
        TouchTrace.reset()
        field.selection?.let { return typeOver(it, word) }
        write(if (textBefore.lastOrNull()?.isWhitespace() != false) word else " $word")
        ahead = Ahead.GLIDED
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
    private fun endWord(endingChar: Char?, start: Start): Boolean {
        val word = wordBefore(start)
        val isAsked = word.isNotEmpty() && start.ahead != Ahead.GLIDED
        val corrected = if (isAsked) help.correctionAtWordEnd(help.contentOf(field()), endingChar) else null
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
        if (isSpaceTaken) takeOutSpace(start.ahead)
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
