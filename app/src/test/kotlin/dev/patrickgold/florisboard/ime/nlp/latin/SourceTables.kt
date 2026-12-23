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

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * The text tables that the packs in the APK are made of ([PackedTables]), read the plain way: what a pack is compared
 * with, and what a test asks that is about the tables themselves.
 */
internal object SourceTables {
    private fun lines(text: String): Sequence<String> =
        text.lineSequence().filter { it.isNotEmpty() && !it.startsWith("#") }

    /** `<lang>.json` in the order of the file. */
    fun words(lang: String): Map<String, Int> = Json.decodeFromString(
        MapSerializer(String.serializer(), Int.serializer()), EvalKeyboard.dictFile("$lang.json").readText(),
    )

    /** The keys and counts of a table in [NgramIndex]'s format. */
    fun counts(name: String): Map<String, Int> = lines(EvalKeyboard.dictFile(name).readText())
        .associate { line -> line.substringBefore('\t') to line.substringAfter('\t').toInt() }

    /**
     * `misspelling<TAB>correction` lines, as in en_corrections.txt. Lines starting with `#` are the header, and a line
     * without both halves is skipped.
     */
    fun corrections(text: String): Map<String, String> = lines(text).map { it.split('\t') }
        .filter { it.size >= 2 && it[0].isNotEmpty() && it[1].isNotEmpty() }
        .associate { it[0].lowercase(Locale.ROOT) to it[1] }

    /** The misspellings of the same lines that have a third field, `lower`: they are answered only in lower case. */
    fun lowerCaseOnly(text: String): Set<String> = lines(text).map { it.split('\t') }
        .filter { it.size == 3 && it[0].isNotEmpty() && it[1].isNotEmpty() && it[2] == "lower" }
        .map { it[0].lowercase(Locale.ROOT) }.toSet()

    fun rareForms(): List<String> = lines(EvalKeyboard.dictFile("en_rare_forms.txt").readText()).toList()

    /** An ARPA file's n-grams by their words, with the values as the doubles their text gives. */
    class Ngrams(text: String) {
        /** The 1-grams, the 2-grams and the 3-grams. */
        val values: List<Map<String, Double>>
        private val weights = HashMap<String, Double>()

        init {
            val sections = List(3) { LinkedHashMap<String, Double>() }
            var section: MutableMap<String, Double>? = null
            for (line in text.lineSequence()) {
                if (line.startsWith("\\")) {
                    section = if (line.endsWith("-grams:")) sections[line[1] - '1'] else null
                } else if (line.isNotEmpty()) {
                    val fields = line.split('\t')
                    section?.put(fields[1], fields[0].toDouble())
                    if (section != null && fields.size > 2) weights[fields[1]] = fields[2].toDouble()
                }
            }
            values = sections
        }

        /** log10 P([word] | [before]), backing off as the ARPA format defines it. */
        fun lp10(word: String, vararg before: String): Double =
            values[before.size][(before.asList() + word).joinToString(" ")]
                ?: ((weights[before.joinToString(" ")] ?: 0.0) + lp10(word, *before.copyOfRange(1, before.size)))
    }

    fun ngrams(): Ngrams = Ngrams(EvalKeyboard.dictFile("en_apostrophe_ngrams.txt").readText())
}
