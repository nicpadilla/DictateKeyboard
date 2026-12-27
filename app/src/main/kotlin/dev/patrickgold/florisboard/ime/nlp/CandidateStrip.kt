/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * While the finger is down, show only the swipe guess. Keep accepting ordinary answers
 * underneath it so cancellation reveals the latest one. NlpManager serializes updates.
 */
internal class CandidateStrip {
    private val shown = MutableStateFlow(emptyList<SuggestionCandidate>())
    val visible = shown.asStateFlow()
    private var latest = shown.value

    @Volatile
    var previewing = false
        private set

    fun offer(words: List<SuggestionCandidate>) {
        latest = words
        if (!previewing) shown.value = words
    }

    fun preview(word: SuggestionCandidate?) {
        previewing = word != null
        shown.value = if (word == null) latest else listOf(word)
    }

    fun clear() {
        latest = emptyList()
        preview(null)
    }
}
