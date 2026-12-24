/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.editor

import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace

/**
 * This content with the cursor behind the word it stands in, `wierd|` for `wi|erd`, or null where no letter of the word
 * is behind the cursor.
 *
 * The composing word ends at the cursor, because it is found by looking back from it. That is right while a word is
 * typed. Whoever puts the cursor into an older word wants something for the word, and a pick from the strip replaces
 * all of it ([completionReplacementRange]): for `wi` the strip offered "with", which then stood in place of `wierd`.
 */
internal fun EditorContent.withCursorBehindWord(): EditorContent? {
    if (!localSelection.isCursorMode || localComposing.isNotValid) return null
    if (localComposing.end != localSelection.end) return null
    val tail = wordTailLength(textAfterSelection)
    if (tail == 0) return null
    val word = EditorRange(localComposing.start, localComposing.end + tail)
    return copy(localSelection = EditorRange.cursor(word.end), localComposing = word, localCurrentWord = word)
}

/**
 * Whether the letters in front of the cursor are a word being written in front of another, `jus|call` on the way to
 * "just call", and no half of one: every one of them was typed just now. What is offered for it completes it, and must
 * not take the other word with it.
 */
internal fun EditorContent.isInFrontOfAnotherWord(): Boolean =
    wordTailLength(textAfterSelection) > 0 && TouchTrace.wasFullyTyped(currentWordText)
