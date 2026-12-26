package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.endsAsWritten
import dev.patrickgold.florisboard.ime.editor.readsAs
import dev.patrickgold.florisboard.ime.nlp.latin.WordRun

/**
 * A silent change the keyboard made to the word that had just been typed: [replaced] is what was typed, [inserted] the
 * word that now stands, and [start] where in the editor it begins, or -1 where that is not known. The same word further
 * along the text is not this correction.
 *
 * Only ever a silent one. Tapping a suggestion in the strip is a decision the user made, and does not want undone by a
 * backspace they meant for the letter before it.
 *
 * [ending] is what the key that ended the word wrote behind it, where that is known: an emoji, `!!`, or a mark with the
 * space the keyboard puts behind it by a setting. Nothing was typed since then, so it stands in the way of no undo.
 */
internal data class AutoCorrection(
    val inserted: String,
    val replaced: String,
    val change: SilentChange,
    val start: Int,
    val ending: String = "",
    val compound: CompoundPrefix? = null,
) {
    // The editor replaces only the last part. A refusal applies to the whole spelling.
    val typedForUndo: String get() = compound?.text.orEmpty() + replaced
    val correctedForUndo: String get() = compound?.text.orEmpty() + inserted

    /**
     * What stands between the corrected word and the cursor, as [textBeforeCursor] reads, or null when the word does
     * not stand right before the cursor at all and nothing may be assumed about it. "" at the word itself, otherwise
     * the one character that ended it: the space, a mark or a line break. More than one only where a single key wrote
     * them ([ending]); a space the user typed behind the mark is a key press later, and the correction is then left
     * behind.
     *
     * [cursor] is the cursor's place in the editor, or -1 where that is not known: a cursor moved on to the same word
     * further along the text is not at this correction.
     */
    fun boundaryBefore(textBeforeCursor: String, cursor: Int): String? {
        for (length in setOf(0, 1, ending.length)) {
            if (!textBeforeCursor.dropLast(length).endsAsWritten(inserted)) continue
            val boundary = textBeforeCursor.takeLast(length)
            if (length > 1 && boundary != ending) continue
            if (start >= 0 && cursor >= 0 && cursor != start + inserted.length + length) continue
            return boundary
        }
        return null
    }
}

/** The part before a corrected ending. A prefix already in the editor stays within this field. */
internal data class CompoundPrefix(val text: String, val mayLearn: Boolean = false) {
    companion object {
        fun before(textBeforeCursor: CharSequence, word: String): CompoundPrefix? {
            val at = textBeforeCursor.length - word.length
            if (at < 2 || textBeforeCursor[at - 1] != '-' || word.isEmpty() || word.length >= WordRun.MAX_LENGTH ||
                !textBeforeCursor.endsWith(word) || !word.all { it.isLetterOrDigit() }
            ) return null
            var start = at - 1
            while (start > 0) {
                val ch = textBeforeCursor[start - 1]
                if (ch != '-' && !ch.isLetterOrDigit()) break
                start--
                if (textBeforeCursor.length - start > WordRun.MAX_LENGTH) return null
            }
            val prefix = textBeforeCursor.substring(start, at)
            if (prefix.startsWith('-') || "--" in prefix) return null
            return CompoundPrefix(prefix)
        }
    }
}

/**
 * What a silent change was, which decides what follows it (keyboards phase 4b):
 *  - [CORRECTION], a typo fixed: marked in the field, offered back in the strip, and not made again once it
 *    has been taken back;
 *  - [CAPITAL], a word or name written with a capital: neither marked nor offered back right away, but taken back by
 *    the backspace, or once the cursor comes to the word again, and not made again after;
 *  - [CONVERSION], the character a shape-based language turns its input into: no correction at all, so taking
 *    it back must not stop the next Space from making it.
 */
internal enum class SilentChange { CORRECTION, CAPITAL, CONVERSION }

/** What it is to write [corrected] for the word [typed], in a language that converts nothing. */
internal fun silentChangeOf(typed: String, corrected: String): SilentChange =
    if (typed.lowercase().readsAs(corrected.lowercase())) SilentChange.CAPITAL else SilentChange.CORRECTION

/**
 * The correction the user turned down before it was made: [picked] in the strip is the very word they [typed], while
 * [marked] stood ready for the next Space. Null for any other pick, which says nothing about the typed word.
 */
internal fun turnedDown(picked: String, typed: String, marked: String?): AutoCorrection? {
    if (picked != typed || marked == null || marked == typed) return null
    return AutoCorrection(inserted = marked, replaced = typed, change = silentChangeOf(typed, marked), start = -1)
}

/** [text], which begins at [start] in the editor, as it read before these changes, the last of them given first. */
internal fun List<AutoCorrection>.takenOutOf(text: String, start: Int): String = fold(text) { before, correction ->
    val at = correction.start - start
    before.replaceRange(at, at + correction.inserted.length, correction.replaced)
}
