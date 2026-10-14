/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import java.util.Locale
import kotlin.test.Test

/**
 * What the search two edits away costs the keystroke (keyboards project, phase 5): `suggest()` for words with two
 * errors, which no closer reading fixes, with the search and without it. Measured on a desktop JVM, so the ratio is
 * the point, not the microseconds: a phone runs the same code several times slower (upstream measured the distance-2
 * walk at 5–40 ms a keystroke on a Galaxy A55).
 */
class SpellingSpeedTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    // Two errors each, from four letters to twelve, typed without taps.
    private val typed = listOf(
        "Is it " to "trye", "We had " to "lnuhc", "It was a " to "srtnage", "I will " to "remmeber",
        "That is " to "beautifl", "The " to "goverment", "A " to "repsonsability", "Please " to "accomodtae",
        "It is " to "probabley", "We need " to "infromatoin",
    )

    /**
     * Microseconds per `suggest()` for the words, at Space only, or [keyByKey] for every letter from the third on,
     * as the keyboard asks while the word is typed.
     */
    private fun microsPerSuggest(provider: LatinLanguageProvider, rounds: Int, keyByKey: Boolean = false): Double {
        val contents = typed.flatMap { (prefix, word) ->
            (if (keyByKey) (3..word.length) else listOf(word.length)).map { letters ->
                val text = prefix + word.take(letters)
                val composing = EditorRange(prefix.length, text.length)
                EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            }
        }
        val start = System.nanoTime()
        runBlocking {
            repeat(rounds) {
                for (content in contents) provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true)
            }
        }
        return (System.nanoTime() - start) / 1e3 / (rounds * contents.size)
    }

    @Test
    fun `the search two edits away costs the keystroke little`() {
        val with = LatinLanguageProvider(ShippedHost(prefs))
        val without = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = CorrectionReaders.Tuning(twoEditMinLength = Int.MAX_VALUE)
        }
        // Load the word list and tables, and let the JIT settle, before anything is timed.
        repeat(5) {
            microsPerSuggest(with, 20)
            microsPerSuggest(without, 20)
        }
        // Alternated and repeated, and the medians kept: a desktop JVM's timings wander by a third from one run to
        // the next.
        println()
        println("=== keyboards phase 5 · suggest() for words with two errors, median of 9 ===")
        for (keyByKey in listOf(false, true)) {
            val rounds = if (keyByKey) 10 else 40
            val withTimes = ArrayList<Double>()
            val withoutTimes = ArrayList<Double>()
            repeat(9) {
                withTimes.add(microsPerSuggest(with, rounds, keyByKey))
                withoutTimes.add(microsPerSuggest(without, rounds, keyByKey))
            }
            val withMedian = withTimes.sorted()[withTimes.size / 2]
            val withoutMedian = withoutTimes.sorted()[withoutTimes.size / 2]
            val at = if (keyByKey) "every key press," else "at Space,"
            fun line(what: String, micros: Double) =
                println(String.format(Locale.ROOT, "%-42s %8.1f us per call", "$at $what", micros))
            line("with the two-edit search:", withMedian)
            line("without it:", withoutMedian)
            line("the search:", withMedian - withoutMedian)
        }
    }
}
