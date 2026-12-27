/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.text.gestures

import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.keyboard.KeyboardManager.InternalField
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlidePositionTest {
    private val normal = KeyVariation.NORMAL
    private val words = EditorContent(
        "I like ", 0, EditorRange.cursor(7), EditorRange.Unspecified, EditorRange.Unspecified,
    )

    @Test
    fun `a late swipe cannot enter a password field or a new session with the same text`() {
        val original = GlidePosition(1, app = words)
        assertTrue(original.matches(GlidePosition(1, app = words.copy()), normal))
        assertFalse(original.matches(original, KeyVariation.PASSWORD))
        // Reopening the same field and typing then deleting both leave the same words behind.
        assertFalse(original.matches(GlidePosition(2, app = words), normal))
        assertFalse(original.matches(GlidePosition(1), normal))
    }

    @Test
    fun `only the composition may change while recognition runs`() {
        val original = GlidePosition(4, app = words)
        fun accepts(now: EditorContent) = original.matches(GlidePosition(4, app = now), normal)
        assertTrue(accepts(words.copy(localComposing = EditorRange(2, 6))))
        assertFalse(accepts(words.copy(text = "I love ")))
        assertFalse(accepts(words.copy(localSelection = EditorRange.cursor(2))))
        assertFalse(accepts(words.copy(localSelection = EditorRange(2, 7))))
        assertFalse(accepts(words.copy(offset = 8)))
    }

    @Test
    fun `a swipe belongs only to the query and selection it started on`() {
        val query = FieldText("I like ")
        val app = GlidePosition(3, app = words)
        val emoji = GlidePosition(3, InternalField.EMOJI_SEARCH, query)
        assertTrue(emoji.matches(GlidePosition(3, InternalField.EMOJI_SEARCH, query.copy()), normal))
        assertFalse(emoji.matches(app, normal))
        assertFalse(app.matches(emoji, normal))
        assertFalse(emoji.matches(GlidePosition(3, InternalField.TRANSLATE, query), normal))
        assertFalse(emoji.matches(GlidePosition(4, InternalField.EMOJI_SEARCH, query), normal))
        assertFalse(emoji.matches(GlidePosition(3, InternalField.EMOJI_SEARCH, query.copy(cursor = 0)), normal))
        assertFalse(emoji.matches(GlidePosition(3, InternalField.EMOJI_SEARCH, query.copy(selection = 2..4)), normal))
    }
}
