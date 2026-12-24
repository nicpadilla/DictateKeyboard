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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test

/**
 * Types the cases of a file and writes down everything the English decision weighed, for `tools/autocorrect/fit.py` to
 * fit the weights of [CorrectionOdds] to. The keyboard's own code finds the readings and the evidence, so what is
 * fitted is what will be used.
 *
 * Skips unless `evidence.cases` names a case file, as `tools/autocorrect/cases.py` writes it: a line for each key
 * (`#key`, the letter, the place of its centre in key widths) and for the space bar (`#space`, left, top, right,
 * bottom), then one case a line, in tabs: its id, the set it is of, the text before with `\n` for a line break, the
 * typed word, the word that was meant, and the taps (`x,y` in key widths, `-` for a letter picked from the popup, `;`
 * between them; empty where the word was not typed on the screen). `evidence.out` is the file to write, one JSON object
 * a line.
 */
class CorrectionEvidenceDump {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    @Test
    fun `write down what the decision weighed`() {
        val cases = System.getProperty("evidence.cases")?.let(::File)
        val out = System.getProperty("evidence.out")?.let(::File)
        if (cases == null || out == null) {
            println("skipped: give -Devidence.cases=<cases .tsv> and -Devidence.out=<file .jsonl>")
            return
        }
        val lines = cases.readLines().filter { it.isNotEmpty() }
        val provider = LatinLanguageProvider(ShippedHost(prefs))
        val letters = LetterModel(EvalKeyboard.readDict("en.json").keys)
        KeyProximityInfo.install(layoutOf(lines.filter { it.startsWith("#") }))
        try {
            out.bufferedWriter().use { writer ->
                for (line in lines) {
                    if (line.startsWith("#")) continue
                    writer.appendLine(dump(provider, letters, line.split('\t')).toString())
                }
            }
        } finally {
            KeyProximityInfo.reset()
            TouchTrace.reset()
        }
    }

    private fun layoutOf(keys: List<String>): KeyProximityInfo.Layout {
        val rows = keys.map { it.split('\t') }
        val letters = rows.filter { it[0] == "#key" }
        return KeyProximityInfo.Layout(
            codes = IntArray(letters.size) { letters[it][1].single().code },
            xs = FloatArray(letters.size) { letters[it][2].toFloat() },
            ys = FloatArray(letters.size) { letters[it][3].toFloat() },
            spaceBars = rows.filter { it[0] == "#space" }.map { bar -> FloatArray(4) { bar[it + 1].toFloat() } },
        )
    }

    private fun dump(provider: LatinLanguageProvider, letters: LetterModel, case: List<String>): JsonObject {
        val (id, set, before, typed, meant) = case
        type(typed, case.getOrElse(5) { "" })
        val text = before.replace("\\n", "\n") + typed
        val composing = EditorRange(text.length - typed.length, text.length)
        var seen: CorrectionDecision.Outcome? = null
        provider.onOutcome = { seen = it }
        val strip = runBlocking {
            provider.suggest(
                Subtype.DEFAULT, EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing),
                provider.maxCandidates, true, true,
            )
        }
        val outcome = seen
        return buildJsonObject {
            put("id", id)
            put("set", set)
            put("typed", typed)
            put("meant", meant)
            // What stands there after Space, the other rules' work included.
            put("space", strip.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString() ?: typed)
            if (outcome != null) {
                put("word", word(outcome, letters))
                put("readings", buildJsonArray { outcome.readings.forEach { add(reading(it)) } })
                outcome.decision?.let { put("decision", decision(it)) }
            }
        }
    }

    private fun type(typed: String, taps: String) {
        TouchTrace.reset()
        val points = taps.split(';').takeIf { it.size == typed.length } ?: return
        for ((letter, point) in typed.toList().zip(points)) {
            if (point == "-") {
                TouchTrace.markPendingExact()
            } else {
                val (x, y) = point.split(',').map { it.toFloat() }
                TouchTrace.pendingTap(x, y)
            }
            TouchTrace.commit(letter.toString())
        }
    }

    private fun word(outcome: CorrectionDecision.Outcome, letters: LetterModel) = buildJsonObject {
        val typed = outcome.typed
        put("letters", typed.folded.length)
        put("apostrophe", '\'' in typed.folded)
        put("look", letters.meanLog(typed.folded))
        put("rare", typed.isRareForm)
        put("name", typed.isName)
        put("made_of_words", typed.isMadeOfWords)
        put("context", typed.hasContext)
        put("unknown_before", typed.unknownBefore)
        put("written_before", typed.isWrittenBefore)
        put("taps", typed.points != null)
    }

    private fun reading(reading: Reading) = buildJsonObject {
        put("text", reading.text)
        put("freq", reading.freq)
        put("context", reading.context)
        put("chance", reading.chance)
        put("possible", reading.isPossible)
        put("rival", reading.isRival)
        put("barred", reading.isBarred)
        put("rare", reading.isRare)
        put("loses_s", reading.losesItsS)
        put("small_for_name", reading.isSmallForName)
        reading.split?.let { put("split", if (it.spaceTypedAs == null) "joined" else "letter") }
        reading.missedSpace?.let { put("missed_space", JsonArray(listOf(it.height, it.unpaired).map(::JsonPrimitive))) }
        val slips = reading.slips
        put(
            "slips",
            JsonArray(
                listOf(
                    slips.misHit, slips.tapCost, slips.misspelt, slips.farOff, slips.leftSingle, slips.leftOut,
                    slips.unmarked, slips.typedTwice, slips.strayBeside, slips.stray, slips.swapped,
                    slips.edits, if (slips.atStart) 1 else 0, if (slips.tapsAgree) 1 else 0,
                ).map(::JsonPrimitive),
            ),
        )
    }

    private fun decision(decision: AutoCommitGate.Decision) = buildJsonObject {
        put("lead", decision.lead)
        put("path", decision.path.name)
        put("confidence", decision.confidence)
        put("barred", decision.isBarred)
    }
}
