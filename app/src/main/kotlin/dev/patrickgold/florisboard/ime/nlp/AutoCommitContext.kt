package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.EditorContent

/** An asynchronous suggestion may replace only the word and context it was computed for. */
internal fun autoCommitContextMatches(source: EditorContent, current: EditorContent): Boolean =
    source.localSelection.isCursorMode && current.localSelection.isCursorMode &&
        source.composingText.isNotEmpty() &&
        source.composingText == current.composingText &&
        source.composing == current.composing &&
        source.selection == current.selection &&
        source.textBeforeSelection == current.textBeforeSelection
