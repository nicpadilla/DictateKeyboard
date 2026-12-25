package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.ime.text.composing.Composer

/**
 * The field with [replacement] written over [word], the word the strip answers, and the cursor ready for the next one
 * as [FieldText.replaceWord] leaves it.
 *
 * Over [word] and no more: at the end of `well-knwon` the strip answers `knwon`, while the field takes both halves for
 * one word, and `known` written over it all would lose the first. Where [word] does not end at the cursor, because the
 * cursor stands inside a word or between two, the field's own word is the one to replace.
 */
internal fun FieldText.replaceAnswered(word: String, replacement: String): FieldText {
    if (word.isEmpty() || cursor != wordRange().last || !text.substring(0, cursor).endsWith(word)) {
        return replaceWord(replacement)
    }
    val replaced = replaceBeforeCursor(word.length, replacement)
    val whole = replaced.wordRange()
    return replaced.replaceWord(replaced.text.substring(whole.first, whole.last))
}

/** [typed] written at the cursor and, where nothing is marked, made one letter with those before it by [composer]. */
internal fun FieldText.compose(typed: String, composer: Composer): FieldText {
    if (selection != null) return insert(typed)
    val (replaced, composed) = composer.actionsAt(text.substring(0, cursor), typed)
    return replaceBeforeCursor(replaced, composed)
}

/** [Composer.getActions] for [typed] behind [textBefore]; what one key writes at once, as `.com`, is not composed. */
internal fun Composer.actionsAt(textBefore: String, typed: String): Pair<Int, String> =
    if (typed.codePointCount(0, typed.length) == 1) getActions(textBefore.takeLast(toRead), typed) else 0 to typed
