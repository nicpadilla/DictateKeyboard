/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.dictionary

import dev.patrickgold.florisboard.ime.nlp.latin.DictFold

/**
 * Each saved pair belongs to two lists. A prediction reads the words after the previous word.
 * A possible correction asks where the user has already typed the word, across spellings.
 *
 * Only the results of those lookups leave the index. A suggestion can finish with its snapshot
 * while a new sighting updates the counts.
 */
internal class LearnedPairs(
    private val lang: String,
    rows: List<LearnedBigramEntry>,
    private val hidden: Set<String> = emptySet(),
) {
    private class PairEntry(
        val previous: String,
        val word: String,
        var count: Int,
        val sameStart: PairEntry?,
        val sameEnd: PairEntry?,
    )

    private val following = HashMap<String, PairEntry>()
    private val preceding = HashMap<String, PairEntry>()
    private var lastStart: String? = null
    private var lastWords: Map<String, Int> = emptyMap()

    init {
        // Add to the front of each list. Keep the order of rows where counts tie.
        for (row in rows.asReversed()) add(row.prev, row.word, row.count)
    }

    private fun add(previous: String, word: String, count: Int) {
        val key = DictFold.foldKey(lang, word)
        if (previous in hidden || key in hidden) return
        // Room returns a new string for each row. Reuse repeated words in both lists.
        val sameStart = following[previous]
        val sameEnd = preceding[key]
        val start = sameStart?.previous ?: previous
        val end = if (sameEnd != null && sameEnd.word == word) sameEnd.word else word
        val entry = PairEntry(start, end, count, sameStart, sameEnd)
        following[previous] = entry
        preceding[key] = entry
    }

    /** Every keystroke in a word asks for the same row. */
    @Synchronized
    fun after(previous: String): Map<String, Int> {
        if (previous == lastStart) return lastWords
        var entry = following[previous] ?: return emptyMap()
        val words = buildMap {
            while (true) {
                put(entry.word, entry.count)
                entry = entry.sameStart ?: break
            }
        }
        lastStart = previous
        lastWords = words
        return words
    }

    @Synchronized
    fun before(key: String): Map<String, Int> {
        var entry = preceding[key] ?: return emptyMap()
        return buildMap {
            while (true) {
                put(entry.previous, (get(entry.previous) ?: 0) + entry.count)
                entry = entry.sameEnd ?: break
            }
        }
    }

    /** Called after a successful write, while the store still holds its lock on the language. */
    @Synchronized
    fun note(previous: String, word: String) {
        if (lastStart == previous) lastStart = null
        var entry = following[previous]
        while (entry != null) {
            if (entry.word == word) {
                entry.count++
                return
            }
            entry = entry.sameStart
        }
        add(previous, word, 1)
    }
}
