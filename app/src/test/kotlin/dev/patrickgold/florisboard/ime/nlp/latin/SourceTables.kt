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
}
