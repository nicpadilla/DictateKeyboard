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
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import kotlin.test.Test

/**
 * What the words before cost the keystroke (keyboards project, phase 3): `suggest()` for the word being typed
 * after a few words, with the shipped context tables, and with none, so the context step has nothing to read.
 * The difference is the price of the step. Measured on a desktop JVM, so the ratio is the point, not the
 * microseconds: a phone runs the same code several times slower.
 */
class ContextSpeedTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    /** The shipped files, but no context tables at all. */
    private class NoTablesHost(private val shipped: ShippedHost) : LatinLanguageProvider.Host by shipped {
        override fun openAsset(path: String): InputStream =
            if (path.endsWith("en_context.bin")) throw FileNotFoundException(path) else shipped.openAsset(path)
    }

    private val typed = listOf(
        "I feel so " to "sorr", "Can I get a glass of " to "wated", "Do you want to " to "shar",
        "That was a great " to "movid", "We spent the day at the " to "beach", "See you in " to "may",
        "Let me try to " to "explai", "I will be " to "upetairs", "It never " to "occured",
        "What a lovely " to "evening",
    )

    private fun microsPerSuggest(provider: LatinLanguageProvider, rounds: Int): Double {
        val contents = typed.map { (prefix, word) ->
            val text = prefix + word
            val composing = EditorRange(prefix.length, text.length)
            EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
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
    fun `the words before cost the keystroke little`() {
        val withTables = LatinLanguageProvider(ShippedHost(prefs))
        val withoutTables = LatinLanguageProvider(NoTablesHost(ShippedHost(prefs)))
        // Load the word list and tables, and let the JIT settle, before anything is timed.
        repeat(5) {
            microsPerSuggest(withTables, 50)
            microsPerSuggest(withoutTables, 50)
        }
        // Alternated and repeated, and the medians kept: a desktop JVM's timings wander by a third from one
        // run to the next, which is more than the difference being measured.
        val with = ArrayList<Double>()
        val without = ArrayList<Double>()
        repeat(9) {
            with.add(microsPerSuggest(withTables, 100))
            without.add(microsPerSuggest(withoutTables, 100))
        }
        val withMedian = with.sorted()[with.size / 2]
        val withoutMedian = without.sorted()[without.size / 2]
        println()
        println("=== keyboards phase 3 · suggest() with and without context, median of 9 ===")
        println(String.format(Locale.ROOT, "with the shipped tables:  %7.1f us per call", withMedian))
        println(String.format(Locale.ROOT, "with no context tables:   %7.1f us per call", withoutMedian))
        println(String.format(Locale.ROOT, "the context step:         %7.1f us per call", withMedian - withoutMedian))
    }
}
