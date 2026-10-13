package dev.patrickgold.florisboard.ime.editor

import android.text.InputType

/** Supply sentence casing for prose fields whose apps omit Android's capitalization flag. */
internal fun capitalizationInputFlags(attributes: InputAttributes, action: ImeOptions.Action): Int {
    if (attributes.type != InputAttributes.Type.TEXT || attributes.capsMode != InputAttributes.CapsMode.NONE) {
        return attributes.raw
    }
    if (action == ImeOptions.Action.SEARCH || attributes.flagTextAutoComplete || attributes.flagTextNoSuggestions) {
        return attributes.raw
    }
    return when (attributes.variation) {
        InputAttributes.Variation.NORMAL,
        InputAttributes.Variation.SHORT_MESSAGE,
        InputAttributes.Variation.LONG_MESSAGE,
        InputAttributes.Variation.WEB_EDIT_TEXT,
        InputAttributes.Variation.EMAIL_SUBJECT -> attributes.raw or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        else -> attributes.raw
    }
}
