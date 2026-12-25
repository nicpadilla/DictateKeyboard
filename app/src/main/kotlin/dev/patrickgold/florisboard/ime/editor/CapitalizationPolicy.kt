package dev.patrickgold.florisboard.ime.editor

import android.text.InputType

/**
 * Supply sentence casing for prose fields whose apps omit Android's capitalization flag.
 *
 * Not on a web page: Chrome sends the flag there unless the page asked for none (`autocapitalize=none`, as terminals
 * and login boxes do), and Firefox leaves it out for a text box of one line, so a missing one is no oversight. Nor in a
 * code editor.
 */
internal fun capitalizationInputFlags(
    attributes: InputAttributes,
    action: ImeOptions.Action,
    packageName: String?,
): Int {
    if (attributes.type != InputAttributes.Type.TEXT || attributes.capsMode != InputAttributes.CapsMode.NONE) {
        return attributes.raw
    }
    if (action == ImeOptions.Action.SEARCH || attributes.flagTextAutoComplete || attributes.flagTextNoSuggestions) {
        return attributes.raw
    }
    if (isWebField(attributes) || isCodeApp(packageName)) return attributes.raw
    return when (attributes.variation) {
        InputAttributes.Variation.NORMAL,
        InputAttributes.Variation.SHORT_MESSAGE,
        InputAttributes.Variation.LONG_MESSAGE,
        InputAttributes.Variation.EMAIL_SUBJECT -> attributes.raw or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        else -> attributes.raw
    }
}
