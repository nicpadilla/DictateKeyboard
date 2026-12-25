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

/**
 * How long Space waits for the suggestion of the word it ends, by whether the language is read yet
 * ([SuggestionProvider.isWarm]).
 *
 * Once it is, an answer that is not there is being worked out, and [AUTO_COMMIT_WAIT_MS] is time enough for it. While
 * the tables are still being read an answer can take as long as they do, and then the same wait is wrong twice over:
 * too short for the first word after a start, which is the one that would still be corrected, and too often for a
 * language whose list takes many seconds on a slow phone, where every single word would end in a key that sticks for
 * nothing. So until the language is read, all its words together have [FIRST_WAIT_MS].
 *
 * Used on the main thread only, by [NlpManager.getAutoCommitCandidate].
 */
internal class SpaceWait {
    /** The language being read, and what Space has waited for it so far; null once there is nothing to wait for. */
    private var reading: String? = null
    private var waitedMs = 0L

    /** The longest Space may wait for a word of [language]. */
    fun limitMs(language: String, isWarm: Boolean): Long {
        if (isWarm) {
            reading = null
            return AUTO_COMMIT_WAIT_MS
        }
        if (language != reading) {
            reading = language
            waitedMs = 0L
        }
        return (FIRST_WAIT_MS - waitedMs).coerceAtLeast(LEAST_WAIT_MS)
    }

    /** Space has waited [ms] under the limit it was given last. */
    fun waited(ms: Long) {
        waitedMs += ms
    }

    companion object {
        /** What the words typed while a language is being read may wait in all. */
        const val FIRST_WAIT_MS = 400L

        /** What is left once that is used up: enough to take an answer that is there, too little to be felt. */
        const val LEAST_WAIT_MS = 20L
    }
}
