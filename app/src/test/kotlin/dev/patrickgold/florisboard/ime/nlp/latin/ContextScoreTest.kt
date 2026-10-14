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
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The words before in the corrector's decision (keyboards project, phase 3): how expected a word is after them,
 * and which capital they ask for. `DevSetReplayTest` measures what both are worth on the development cases.
 */
class ContextScoreTest {

    private fun table(vararg lines: String) = NgramIndex.parse(lines.joinToString("\n", postfix = "\n"))

    private val tuning = CorrectionReaders.Tuning()

    private val pairs = table(
        "of tea\t90", "of the\t900", "of water\t10", "ripe banana\t5", "ripe fruit\t5", "the banana\t5", "the end\t995",
    )
    private val triples = table("glass of milk\t5", "glass of water\t23", "glass of wine\t40")

    // How often the whole corpus follows each history, more than the rows the tables kept add up to.
    private val totals = table("glass of\t80", "of\t2000", "ripe\t12", "the\t5000")

    private fun score(context: List<String>, bigrams: NgramIndex = pairs, trigrams: NgramIndex = triples) =
        LatinLanguageProvider.contextScore(context, bigrams, trigrams, totals, tuning)

    @Test
    fun `nothing for a word never seen there, more the more it is expected`() {
        assertEquals(0.0, tuning.context(0.0))
        assertEquals(tuning.contextWeight * ln(2.0), tuning.context(tuning.contextReference), 1e-9)
        assertTrue(tuning.context(1e-4) < tuning.context(1e-3))
    }

    @Test
    fun `the words before never count for much more than frequency does`() {
        // Seen after its history every time, a word would have scored 10.4 nats against the 4 nats between the
        // rarest word and the commonest.
        assertEquals(tuning.contextCap, tuning.context(1.0))
        assertTrue(tuning.contextCap <= 1.25 * TouchScoring.LM_SPAN)
    }

    @Test
    fun `two words before are used when the table saw the triple often enough`() {
        val ctx = score(listOf("glass", "of"))
        assertEquals(tuning.context(23.0 / 80), ctx("water"), 1e-9)
        // Seen five times only, below the floor: the pair decides, and it never saw "of milk".
        assertEquals(0.0, ctx("milk"))
        // No triple at all: the pair, as a share of everything that followed "of".
        assertEquals(tuning.context(90.0 / 2000), ctx("tea"), 1e-9)
    }

    @Test
    fun `a pair counts as a share of its history, not as a count`() {
        // Five sightings each, but "ripe" is followed by little else and "the" by everything.
        val afterRipe = score(listOf("ripe"), trigrams = NgramIndex.EMPTY)("banana")
        val afterThe = score(listOf("the"), trigrams = NgramIndex.EMPTY)("banana")
        assertTrue(afterRipe > afterThe, "after ripe $afterRipe, after the $afterThe")
        assertEquals(tuning.context(5.0 / 12), afterRipe, 1e-9)
    }

    @Test
    fun `no words before, or ones the tables do not know, say nothing`() {
        assertEquals(0.0, score(emptyList())("water"))
        assertEquals(0.0, score(listOf("zebra"))("water"))
        assertEquals(0.0, score(listOf("of"), NgramIndex.EMPTY, NgramIndex.EMPTY)("the"))
        // A history without its total cannot be weighed, so it says nothing rather than something wrong.
        val noTotals = LatinLanguageProvider.contextScore(listOf("of"), pairs, triples, NgramIndex.EMPTY, tuning)
        assertEquals(0.0, noTotals("the"))
    }

    @Test
    fun `the shipped totals cover and bound every history of the shipped tables`() {
        // A history the totals miss would give its words no context at all, and a total below what the table's own
        // rows add up to would make a share larger than one.
        val totals = NgramIndex.parse(EvalKeyboard.dictFile("en_history_totals.txt").readText())
        for (name in listOf("en_bigrams.txt", "en_trigrams.txt")) {
            val rows = HashMap<String, Long>()
            EvalKeyboard.dictFile(name).forEachLine { line ->
                val tab = line.indexOf('\t')
                val space = line.lastIndexOf(' ', tab)
                if (tab > 0 && space > 0) {
                    rows.merge(line.substring(0, space), line.substring(tab + 1).toLong(), Long::plus)
                }
            }
            val short = rows.filter { (history, sum) -> totals.countOf(history) < sum }
            assertTrue(rows.size > 10_000, "$name: ${rows.size} histories")
            assertEquals(emptyMap(), short.entries.take(5).associate { it.key to it.value }, "$name: below the rows")
        }
    }

    // ── Capitals that depend on meaning ─────────────────────────────────────────────────────────────

    private val capitals = table(
        "in May\t429", "in may\t2", "named Bill\t40", "of Turkey\t10", "of turkey\t9", "you May\t3", "you may\t2600",
    )

    private fun capital(word: String, previous: String?, table: NgramIndex = capitals) =
        LatinLanguageProvider.capitalByContext(word, previous, table, tuning.capitalMinCount, tuning.capitalRatio)

    @Test
    fun `the word before decides the capital`() {
        assertEquals("May", capital("may", "in"))
        assertNull(capital("may", "you"), "you may")
        assertEquals("Bill", capital("bill", "named"))
    }

    @Test
    fun `a capital needs a clear lead over the lowercase form`() {
        // "the rest of turkey" and "a slice of turkey" are about as common as each other.
        assertNull(capital("turkey", "of"))
    }

    @Test
    fun `no word before, or one the table never saw, leaves the word as typed`() {
        assertNull(capital("may", null))
        assertNull(capital("may", "zebra"))
        assertNull(capital("may", "in", NgramIndex.EMPTY))
    }

    /** The shipped table, for the words it must leave alone. */
    private val shippedCapitals by lazy { NgramIndex.parse(EvalKeyboard.dictFile("en_capitals.txt").readText()) }

    @Test
    fun `the shipped table leaves common nouns and names of things alone`() {
        for ((previous, word) in listOf(
            "in" to "new", // New York, but a word the dictionary has no capital for
            "the" to "university",
            "for" to "windows",
            "wall" to "street",
            "the" to "apple",
            "apple" to "pie",
        )) {
            assertNull(capital(word, previous, shippedCapitals), "$previous $word")
        }
    }

    @Test
    fun `the shipped table writes the month and not the verb`() {
        assertEquals("May", capital("may", "in", shippedCapitals))
        assertNull(capital("may", "you", shippedCapitals))
    }

    // ── The same through the provider, on the shipped word list and tables ─────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    /** What the strip offers after [prefix] for [word], typed without taps (a paste, a hardware keyboard). */
    private fun suggestions(prefix: String, word: String): List<SuggestionCandidate> {
        val provider = LatinLanguageProvider(ShippedHost(prefs))
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
    }

    /** What Space would take after [prefix] for [word]. */
    private fun taken(prefix: String, word: String): String? =
        suggestions(prefix, word).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    @Test
    fun `the shipped tables tell the month from the verb`() {
        val month = suggestions("We are moving house in ", "may")
        assertTrue(month.any { it.text.toString() == "May" }, "the month is offered: ${month.map { it.text }}")
        // Space writes it only once the rule is measured right often enough on text it was not counted from.
        val expected = if (LatinLanguageProvider.CAPITALS_AT_SPACE) "May" else null
        assertEquals(expected, taken("We are moving house in ", "may"))
        val verb = suggestions("Ask the teacher if you ", "may")
        assertTrue(verb.none { it.text.toString() == "May" }, "the verb is left alone: ${verb.map { it.text }}")
        assertNull(taken("Ask the teacher if you ", "may"))
    }

    @Test
    fun `a plural the words before expect keeps its letters`() {
        // "on mondays" is in the pair table and "on monday's" is not, so the apostrophe stays out and the
        // dictionary's capital comes in.
        assertEquals("Mondays", taken("The shop is shut on ", "mondays"))
    }

    @Test
    fun `a word cut short is completed in context`() {
        assertEquals("sorry", taken("I am so ", "sorr"))
    }

    // ── Every language but English decides as before ────────────────────────────────────────────────

    /**
     * German, typed without taps, offers exactly what it offered before phase 3, in the same order, with the
     * same candidate marked for Space (`*`): the lists were recorded from the phase 2b build. Phase 3 changes
     * only English, until another language's corrector is measured.
     */
    @Test
    fun `a German subtype gets the candidates it got before`() {
        val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        val provider = LatinLanguageProvider(ShippedHost(prefs))
        for ((prefix, word, before) in listOf(
            Triple("Ich ", "wiel", "Wieland wiel *weil wie will wieder willst wieso"),
            Triple("Das ist ein ", "Hasu", "Hasu *Haus Hause Hau Hast Hasse Hausaufgaben Haufen"),
            Triple("Er ", "kommmt", "kommmt *kommt kommst"),
            Triple("", "Strasse", "Strasse *Straße Strass Stressen"),
            Triple("Ich ", "weis", "weise Weisheit weisen weist weiser weis weismachen Weisheiten"),
            Triple("Er sagte, ", "dsa", "dsa *das dass da Dia dasselbe draußen dran"),
            Triple("Das ist ", "schon", "schon schön schonen Schonmal schone schonend Schoner schont"),
        )) {
            val text = prefix + word
            val composing = EditorRange(prefix.length, text.length)
            val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            val now = runBlocking { provider.suggest(german, content, provider.maxCandidates, true, true) }
                .joinToString(" ") { (if (it.isEligibleForAutoCommit) "*" else "") + it.text }
            assertEquals(before, now, "$prefix[$word]")
        }
    }
}
