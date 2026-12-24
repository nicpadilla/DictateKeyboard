package dev.patrickgold.florisboard.ime.nlp

/**
 * A silent change the keyboard made to the word that had just been typed: [replaced] is what was typed, [inserted] the
 * word that now stands, and [start] where in the editor it begins, or -1 where that is not known. The same word further
 * along the text is not this correction.
 *
 * Only ever a silent one. Tapping a suggestion in the strip is a decision the user made, and does not want undone by a
 * backspace they meant for the letter before it.
 *
 * [spaceAfterMark] says that the mark that ended the word was written with a space behind it, by the setting that puts
 * one there: nothing the user typed, so that it stands in the way of no undo.
 */
internal data class AutoCorrection(
    val inserted: String,
    val replaced: String,
    val change: SilentChange,
    val start: Int,
    val spaceAfterMark: Boolean = false,
) {
    /**
     * What stands between the corrected word and the cursor, as [textBeforeCursor] reads, or null when the word does
     * not stand right before the cursor at all and nothing may be assumed about it. "" at the word itself, otherwise
     * the one character that ended it: the space, a mark or a line break. And the space behind a mark, where the
     * keyboard wrote it ([spaceAfterMark]); one the user typed is a key press later, and the correction is then left
     * behind.
     *
     * [cursor] is the cursor's place in the editor, or -1 where that is not known: a cursor moved on to the same word
     * further along the text is not at this correction.
     */
    fun boundaryBefore(textBeforeCursor: String, cursor: Int): String? {
        for (length in 0..if (spaceAfterMark) 2 else 1) {
            if (!textBeforeCursor.dropLast(length).endsWith(inserted)) continue
            val boundary = textBeforeCursor.takeLast(length)
            if (length == 2 && !isMarkAndSpace(boundary)) continue
            if (start >= 0 && cursor >= 0 && cursor != start + inserted.length + length) continue
            return boundary
        }
        return null
    }

    private fun isMarkAndSpace(boundary: String): Boolean =
        boundary[1] == ' ' && !boundary[0].isLetterOrDigit() && !boundary[0].isWhitespace()
}

/**
 * What a silent change was, which decides what follows it (keyboards phase 4b):
 *  - [CORRECTION], a typo fixed: marked in the field, offered back in the strip, and not made again once it
 *    has been taken back;
 *  - [CAPITAL], a word the language capitalises: taken back only by the backspace, and not made again after;
 *  - [CONVERSION], the character a shape-based language turns its input into: no correction at all, so taking
 *    it back must not stop the next Space from making it.
 */
internal enum class SilentChange { CORRECTION, CAPITAL, CONVERSION }

/** What it is to write [corrected] for the word [typed], in a language that converts nothing. */
internal fun silentChangeOf(typed: String, corrected: String): SilentChange =
    if (typed.equals(corrected, ignoreCase = true)) SilentChange.CAPITAL else SilentChange.CORRECTION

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
