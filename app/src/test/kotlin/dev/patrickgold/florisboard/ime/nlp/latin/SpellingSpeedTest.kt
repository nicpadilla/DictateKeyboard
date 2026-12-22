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

    /** Which key presses of the words are timed. */
    private enum class Presses(val label: String) {
        SPACE("at Space,"),
        EVERY_KEY("every key press,"),
        /**
         * The key presses at which the search may run: five letters or more that begin no word. It is skipped there
         * too where a closer reading would be taken.
         */
        MAY_SEARCH("where it may search,"),
    }

    private val beginsAWord: (String) -> Boolean by lazy {
        val words = EvalKeyboard.readDict("en.json").keys.map { it.lowercase() }.sorted().toTypedArray()
        val index = TouchBeamDecoder.PrefixIndex(words)
        val begins: (String) -> Boolean = { index.rangeOf(it.lowercase()) >= 0 }
        begins
    }

    private fun lettersTimed(word: String, presses: Presses): List<Int> = when (presses) {
        Presses.SPACE -> listOf(word.length)
        Presses.EVERY_KEY -> (3..word.length).toList()
        Presses.MAY_SEARCH -> (CorrectionReaders.Tuning().twoEditMinLength..word.length)
            .filter { !beginsAWord(word.take(it)) }
    }

    /**
     * Microseconds per `suggest()` for the words, at Space only, at every letter from the third on, as the keyboard
     * asks while the word is typed, or at the key presses where the search may run ([Presses]).
     */
    private fun microsPerSuggest(
        provider: LatinLanguageProvider,
        rounds: Int,
        presses: Presses = Presses.SPACE,
    ): Double {
        val contents = typed.flatMap { (prefix, word) ->
            lettersTimed(word, presses).map { letters ->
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
        for (presses in Presses.entries) {
            val rounds = if (presses == Presses.EVERY_KEY) 10 else 40
            val withTimes = ArrayList<Double>()
            val withoutTimes = ArrayList<Double>()
            repeat(9) {
                withTimes.add(microsPerSuggest(with, rounds, presses))
                withoutTimes.add(microsPerSuggest(without, rounds, presses))
            }
            val withMedian = withTimes.sorted()[withTimes.size / 2]
            val withoutMedian = withoutTimes.sorted()[withoutTimes.size / 2]
            val at = presses.label
            if (presses == Presses.MAY_SEARCH) {
                println("(${typed.sumOf { lettersTimed(it.second, presses).size }} key presses where it may search)")
            }
            fun line(what: String, micros: Double) =
                println(String.format(Locale.ROOT, "%-46s %8.1f us per call", "$at $what", micros))
            line("with the two-edit search:", withMedian)
            line("without it:", withoutMedian)
            line("the search:", withMedian - withoutMedian)
        }
    }

    // Words of the list at Space, most with partners one slip away (keyboards project, phase 6), and the same with the
    // next word begun, as the revision is asked.
    private val known = listOf(
        "I just got " to "hone", "Let's go for a long " to "wall", "Congrats on the new " to "jog",
        "We are going to the " to "park", "I will see you " to "later", "She said that " to "it",
        "Thanks for " to "your", "Can you send me the " to "file", "They were " to "there", "It was a " to "good",
    )
    private val next = listOf("from", "after", "at", "now", "today", "was", "help", "today", "yesterday", "day")

    private fun composing(text: String, word: String): EditorContent {
        val range = EditorRange(text.length - word.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    /** Median microseconds per call of [call] over [contents], of 9 timings of [rounds] rounds each. */
    private fun medianMicros(
        contents: List<EditorContent>,
        rounds: Int,
        call: suspend (EditorContent) -> Unit,
    ): Double {
        val times = (1..9).map {
            val start = System.nanoTime()
            runBlocking { repeat(rounds) { for (content in contents) call(content) } }
            (System.nanoTime() - start) / 1e3 / (rounds * contents.size)
        }
        return times.sorted()[times.size / 2]
    }

    @Test
    fun `real-word typos cost Space little`() {
        val on = LatinLanguageProvider(ShippedHost(prefs))
        // No typed word is common enough to have partners: the strip and the revision stop at once.
        val off = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = CorrectionReaders.Tuning(realWordTypedMinFreq = Int.MAX_VALUE)
        }
        val atSpace = known.map { (prefix, word) -> composing(prefix + word, word) }
        val withNext = known.zip(next).map { (pair, word) -> composing(pair.first + pair.second + " " + word, word) }
        suspend fun suggest(p: LatinLanguageProvider, c: EditorContent) {
            p.suggest(Subtype.DEFAULT, c, p.maxCandidates, true, true)
        }
        repeat(5) {
            medianMicros(atSpace, 5) { suggest(on, it) }
            medianMicros(atSpace, 5) { suggest(off, it) }
            medianMicros(withNext, 5) { on.revisionBefore(Subtype.DEFAULT, it) }
        }
        println()
        println("=== keyboards phase 6 · real-word typos at Space, median of 9 ===")
        fun line(what: String, micros: Double) =
            println(String.format(Locale.ROOT, "%-46s %8.1f us per call", what, micros))
        val suggestOn = medianMicros(atSpace, 40) { suggest(on, it) }
        val suggestOff = medianMicros(atSpace, 40) { suggest(off, it) }
        line("suggest(), with the strip's lead:", suggestOn)
        line("suggest(), without it:", suggestOff)
        line("the lead:", suggestOn - suggestOff)
        val reviseOn = medianMicros(withNext, 40) { on.revisionBefore(Subtype.DEFAULT, it) }
        val reviseOff = medianMicros(withNext, 40) { off.revisionBefore(Subtype.DEFAULT, it) }
        line("revisionBefore():", reviseOn)
        line("revisionBefore(), with no partners:", reviseOff)
    }

    // The apostrophe pairs' plain words (keyboards project, apostrophe pairs), half with the apostrophe missing and half
    // meant as typed, each with the next word typed after it, as the revision is asked at each of its letters.
    private val plainWords = listOf(
        "Hello, " to "were", "Hey, " to "its", "Hi Sam, " to "your", "Hi Dad, " to "well", "Hey Alex, " to "lets",
        "I knew we " to "were", "The bakery kept " to "its", "I missed " to "your", "You might as " to "well",
        "My sister has been " to "ill",
    )
    private val afterPlain = listOf("going", "me", "invited", "be", "grab", "late", "doors", "party", "come", "since")

    @Test
    fun `the apostrophe pairs cost the keystroke little`() {
        val on = LatinLanguageProvider(ShippedHost(prefs))
        val off = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = CorrectionReaders.Tuning(apostrophePairs = false)
        }
        val atSpace = plainWords.map { (prefix, word) -> composing(prefix + word, word) }
        val everyKeyOfNext = plainWords.zip(afterPlain).flatMap { (pair, next) ->
            (1..next.length).map { composing(pair.first + pair.second + " " + next.take(it), next.take(it)) }
        }
        // Words of no pair, as most are: what the pairs add where they do not apply.
        val otherWords = known.map { (prefix, word) -> composing(prefix + word, word) }
        suspend fun suggest(p: LatinLanguageProvider, c: EditorContent) {
            p.suggest(Subtype.DEFAULT, c, p.maxCandidates, true, true)
        }
        // The pairs' tables, read in their own job as `preload` starts it, and waited for here; timed apart, once the word
        // list and the other tables are in.
        runBlocking { suggest(on, otherWords.first()) }
        val loadStart = System.nanoTime()
        runBlocking { on.readApostropheTables().join() }
        val loadMillis = (System.nanoTime() - loadStart) / 1e6
        repeat(5) {
            medianMicros(atSpace, 5) { suggest(on, it) }
            medianMicros(atSpace, 5) { suggest(off, it) }
            medianMicros(everyKeyOfNext, 5) { on.revisionBefore(Subtype.DEFAULT, it) }
            medianMicros(everyKeyOfNext, 5) { off.revisionBefore(Subtype.DEFAULT, it) }
        }
        println()
        println("=== keyboards · apostrophe pairs, median of 9 ===")
        println(String.format(Locale.ROOT, "%-46s %8.1f ms", "the tables read, in their own job:", loadMillis))
        fun line(what: String, micros: Double) =
            println(String.format(Locale.ROOT, "%-46s %8.1f us per call", what, micros))
        val spaceOn = medianMicros(atSpace, 40) { suggest(on, it) }
        val spaceOff = medianMicros(atSpace, 40) { suggest(off, it) }
        line("suggest() at a plain word, with the pairs:", spaceOn)
        line("suggest() at a plain word, without them:", spaceOff)
        line("the strip's ranking:", spaceOn - spaceOff)
        val otherOn = medianMicros(otherWords, 40) { suggest(on, it) }
        val otherOff = medianMicros(otherWords, 40) { suggest(off, it) }
        line("suggest() at other words, with the pairs:", otherOn)
        line("suggest() at other words, without them:", otherOff)
        val reviseOn = medianMicros(everyKeyOfNext, 40) { on.revisionBefore(Subtype.DEFAULT, it) }
        val reviseOff = medianMicros(everyKeyOfNext, 40) { off.revisionBefore(Subtype.DEFAULT, it) }
        line("revisionBefore() at each key of the next word:", reviseOn)
        line("the same without the pairs:", reviseOff)
        line("the revision's weighing:", reviseOn - reviseOff)
    }

    /**
     * How long `preload` takes for English with the apostrophe pairs and without them (keyboards project): it starts
     * the pairs' tables in a job of their own and returns without waiting for them, since `NlpManager` holds the
     * providers' lock while it runs. Each round on fresh providers, so that every table is read again; and how long the
     * pairs' job then takes to end.
     */
    @Test
    fun `preload does not wait for the apostrophe pairs' tables`() {
        fun preloadMillis(pairs: Boolean): Pair<Double, Double> {
            val provider = LatinLanguageProvider(ShippedHost(prefs)).apply {
                tuning = CorrectionReaders.Tuning(apostrophePairs = pairs)
            }
            val start = System.nanoTime()
            runBlocking { provider.preload(Subtype.DEFAULT) }
            val preloaded = System.nanoTime()
            if (pairs) runBlocking { provider.readApostropheTables().join() }
            return (preloaded - start) / 1e6 to (System.nanoTime() - preloaded) / 1e6
        }
        repeat(2) {
            preloadMillis(true)
            preloadMillis(false)
        }
        val with = ArrayList<Pair<Double, Double>>()
        val without = ArrayList<Double>()
        repeat(7) {
            with.add(preloadMillis(true))
            without.add(preloadMillis(false).first)
        }
        fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]
        println()
        println("=== keyboards · preload for English, median of 7 ===")
        fun line(what: String, millis: Double) = println(String.format(Locale.ROOT, "%-46s %8.1f ms", what, millis))
        line("preload(), with the apostrophe pairs:", median(with.map { it.first }))
        line("preload(), without them:", median(without))
        line("the pairs' tables, after preload() returned:", median(with.map { it.second }))
    }

    // Two words typed as one (keyboards project, phase 7), each after the words before it, typed without taps.
    private val joined = listOf(
        "Thanks again " to "forthe", "You nailed it, " to "thatis", "Tell me " to "whatis", "Thanks " to "alot",
        "Yes " to "ithink", "Before we start, I have a few questions " to "aboutthe", "Just stack them " to "overthere",
        "Note: " to "itis", "Where " to "isthe", "We sat on the porch for hours " to "andthen",
    )

    @Test
    fun `two words typed as one cost Space little`() {
        val on = LatinLanguageProvider(ShippedHost(prefs))
        // Splits switched off: none is weighed, and nothing about them is worked out.
        val off = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = CorrectionReaders.Tuning(weighSplits = false)
        }
        val atSpace = joined.map { (prefix, word) -> composing(prefix + word, word) }
        val everyKey = joined.flatMap { (prefix, word) ->
            (3..word.length).map { composing(prefix + word.take(it), word.take(it)) }
        }
        suspend fun suggest(p: LatinLanguageProvider, c: EditorContent) {
            p.suggest(Subtype.DEFAULT, c, p.maxCandidates, true, true)
        }
        /** Microseconds per call over [contents], for one round of [rounds]. */
        fun micros(p: LatinLanguageProvider, contents: List<EditorContent>, rounds: Int): Double {
            val start = System.nanoTime()
            runBlocking { repeat(rounds) { for (content in contents) suggest(p, content) } }
            return (System.nanoTime() - start) / 1e3 / (rounds * contents.size)
        }
        repeat(5) {
            micros(on, everyKey, 5)
            micros(off, everyKey, 5)
        }
        println()
        println("=== keyboards phase 7 · two words typed as one, median of 9 ===")
        fun line(what: String, micros: Double) =
            println(String.format(Locale.ROOT, "%-46s %8.1f us per call", what, micros))
        for ((label, contents) in listOf("at Space," to atSpace, "every key press," to everyKey)) {
            // Alternated, as above: a desktop JVM's timings wander from one run to the next.
            val withSplits = ArrayList<Double>()
            val without = ArrayList<Double>()
            repeat(9) {
                withSplits.add(micros(on, contents, 40))
                without.add(micros(off, contents, 40))
            }
            val withMedian = withSplits.sorted()[4]
            val withoutMedian = without.sorted()[4]
            line("$label with splits:", withMedian)
            line("$label without them:", withoutMedian)
            line("$label the splits:", withMedian - withoutMedian)
        }
    }
}
