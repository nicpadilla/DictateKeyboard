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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Replays the benchmark's development cases through Dictate's real correction decision, and compares what
 * Space wrote with what an emulator run's field held 500 ms after Space (keyboards project, phase 3a).
 *
 * ### Why
 *
 * An emulator run of the 757 development cases takes 45 minutes: right for the one run that decides a phase,
 * far too slow to tune a decision on. [AutocorrectEvalTest] runs the decoder in seconds, but on single words
 * without a sentence around them. This runs the whole decision — [LatinLanguageProvider.suggest] with the
 * shipped data, the taps the runner makes, the Space path around it — case by case; [DevSetReplay] says
 * what is real and what is modelled.
 *
 * ### Inputs and outputs
 *
 * All from the keyboards project, so it skips without them, like [ContextCompletionEvalTest]:
 *
 *  - `replay.cases`: the cases, `benchmark/corpus/dev2-en-US.jsonl`;
 *  - `replay.keymap`: the key map the run used, `benchmark/calibration/dictate_v2-keymap.json`;
 *  - `replay.compare`, optional: a results file to compare with — a run's `results.jsonl`, or the
 *    `results.jsonl` an earlier replay wrote, to see which cases a change moved;
 *  - `replay.out`, optional: a folder for this replay's `results.jsonl` and `report.md`.
 *
 * A reference trial whose taps were late or whose text before Space was not the one planned
 * (`timing_valid` or `input_matches` false) does not show what the decision does, so it is listed apart and
 * left out of the agreement figure.
 *
 * Outcomes are classified exactly as `benchmark/runner/score.py` does. No threshold is asserted on them:
 * later phases change the decision on purpose, and this stand is there to show what moved.
 */
class DevSetReplayTest {

    private class Case(json: JsonObject) {
        val id = json.str("id")!!
        val prefix = json.str("prefix")!!
        val typed = json.str("typed")!!
        val boundary = json.str("boundary")!!
        val intent = json.str("intent")!!
        val category = json.str("category")!!
        val acceptable = json.getValue("acceptable").jsonArray.map { it.jsonPrimitive.content }

        val shown get() = "$prefix[$typed]$boundary".replace("\n", "\\n")
    }

    /** One trial of the run compared with: the field 500 ms and 2 s after Space, and why it may not count. */
    private class Trial(val text500: String?, val text2000: String?, val unreliable: String?)

    @Test
    fun replayTheDevelopmentCases() {
        val casesFile = System.getProperty("replay.cases")?.let(::File)
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        if (casesFile?.isFile != true || keyMapFile?.isFile != true) {
            println("\n=== keyboards phase 3a · development-set replay ===")
            println("skipped: give -Dreplay.cases=<cases .jsonl> and -Dreplay.keymap=<key map .json>")
            return
        }
        val compareFile = System.getProperty("replay.compare")?.let(::File)?.takeIf { it.isFile }
        val outDir = System.getProperty("replay.out")?.let(::File)

        val read = casesFile.readLines().filter { it.isNotBlank() }.map { Case(Json.parseToJsonElement(it).jsonObject) }
        // The replay models Space; a case ended by another key is left out and counted, never scored as if
        // Space had ended it.
        val cases = read.filter { it.boundary == " " }
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

        val setupStart = System.nanoTime()
        var setupNanos = 0L
        var replayNanos = 0L
        val results = LinkedHashMap<String, DevSetReplay.Result>()
        val millis = LinkedHashMap<String, Double>()
        DevSetReplay(keyMap, prefs).use { replay ->
            // The word list and tables load on the first suggestion; timed apart from the cases.
            replay.type("we read ", "tge")
            setupNanos = System.nanoTime() - setupStart
            for (case in cases) {
                val start = System.nanoTime()
                results[case.id] = replay.type(case.prefix, case.typed)
                val took = System.nanoTime() - start
                replayNanos += took
                millis[case.id] = took / 1e6
            }
        }
        val outcomes = cases.associate { it.id to classify(it, results.getValue(it.id).text) }
        val reference = compareFile?.let(::readTrials)

        val report = buildString {
            appendLine("=== keyboards phase 3a · development-set replay ===")
            appendLine()
            val otherKeys = read.size - cases.size
            appendLine(
                "- Cases: ${cases.size} from `${casesFile.name}`" +
                    (if (otherKeys > 0) "; $otherKeys ended by a key other than Space are left out." else "."),
            )
            val unit = keyMap.pages.getValue("alpha").getValue("q").let { it.right - it.left + 1 }
            appendLine(fmt("- Key map: `%s`; the decoder measures in the width of its `q` key, %.0f px.", keyMapFile.name, unit))
            appendLine(
                "- Settings: autocorrect ${onOff(prefs.suggestion.autoCorrect.get())}, strength " +
                    "${prefs.correction.autoCorrectStrength.get()}, auto-capitalisation " +
                    "${onOff(prefs.correction.autoCapitalization.get())}, multilingual typing " +
                    "${onOff(prefs.suggestion.multilingualTyping.get())}, word learning ${onOff(prefs.wordLearningIsOn)} " +
                    "with nothing learned, no personal words.",
            )
            val slowest = millis.maxByOrNull { it.value }
            appendLine(
                fmt(
                    "- Time: %d cases in %.1f s, after %.1f s loading the word list and tables; slowest case %.0f ms (%s).",
                    cases.size, replayNanos / 1e9, setupNanos / 1e9, slowest?.value ?: 0.0, slowest?.key,
                ),
            )
            if (compareFile != null) {
                appendLine("- Reference: `${compareFile.parentFile?.name}/${compareFile.name}`, the field 500 ms after Space.")
            }
            appendLine()

            val refOutcomes = reference?.let { trials ->
                cases.associate { it.id to trials[it.id]?.text500?.let { text -> classify(it, text) } }
            }
            appendLine("| Outcome | Replay |" + if (refOutcomes != null) " Reference |" else "")
            appendLine("| --- | ---: |" + if (refOutcomes != null) " ---: |" else "")
            val correct = cases.filter { it.intent == "correct" }
            val keep = cases.filter { it.intent != "correct" }
            for ((label, group, outcome) in listOf(
                Triple("Typos fixed", correct, "fixed"),
                Triple("Missed", correct, "missed"),
                Triple("Wrong word", correct, "wrong_replacement"),
                Triple("Correct text harmed", keep, "harmed"),
                Triple("Preserved", keep, "preserved"),
            )) {
                val ours = rate(group.count { outcomes[it.id] == outcome }, group.size)
                val theirs = refOutcomes?.let { o -> " ${rate(group.count { o[it.id] == outcome }, group.size)} |" }.orEmpty()
                appendLine("| $label | $ours |$theirs")
            }
            appendLine()

            appendLine("| Intent | Category | Measure | Replay |" + if (refOutcomes != null) " Reference |" else "")
            appendLine("| --- | --- | --- | ---: |" + if (refOutcomes != null) " ---: |" else "")
            val categories = cases.groupBy { it.intent to it.category }
                .toSortedMap(compareBy<Pair<String, String>> { it.first != "correct" }.thenBy { it.second })
            for ((key, group) in categories) {
                val measure = if (key.first == "correct") "fixed" else "harmed"
                val ours = rate(group.count { outcomes[it.id] == measure }, group.size)
                val theirs = refOutcomes?.let { o -> " ${rate(group.count { o[it.id] == measure }, group.size)} |" }.orEmpty()
                appendLine("| ${key.first} | ${key.second} | $measure | $ours |$theirs")
            }

            if (reference != null) {
                val reliable = cases.filter { reference[it.id]?.let { t -> t.unreliable == null } == true }
                val setAside = cases.filter { reference[it.id]?.unreliable != null }
                val missing = cases.count { it.id !in reference }
                val differ = reliable.filter { !sameText(results.getValue(it.id).text, reference.getValue(it.id).text500) }
                val agree = reliable.size - differ.size
                appendLine()
                appendLine(
                    fmt(
                        "Agreement with the reference: %d of %d reliable trials (%.1f%%). %d trials set aside, %d not in the reference.",
                        agree, reliable.size, if (reliable.isEmpty()) 0.0 else agree * 100.0 / reliable.size,
                        setAside.size, missing,
                    ),
                )
                appendLine()
                appendLine("Differences on reliable trials (${differ.size}):")
                appendLine()
                appendLine("| Case | Prefix + [typed] | Replay | Reference | What differs | Replay's decision |")
                appendLine("| --- | --- | --- | --- | --- | --- |")
                for (case in differ) {
                    val ours = results.getValue(case.id)
                    val theirs = reference.getValue(case.id)
                    appendLine(
                        "| ${case.id} | `${case.shown}` | ${cell(ours.text, case)} | ${cell(theirs.text500, case)} | " +
                            "${difference(case, ours.text, theirs)} | ${decision(ours)} |",
                    )
                }
                appendLine()
                appendLine("Reference trials set aside (${setAside.size}), not counted above:")
                appendLine()
                appendLine("| Case | Why | Prefix + [typed] | Replay | Reference | Same text |")
                appendLine("| --- | --- | --- | --- | --- | --- |")
                for (case in setAside) {
                    val ours = results.getValue(case.id)
                    val theirs = reference.getValue(case.id)
                    appendLine(
                        "| ${case.id} | ${theirs.unreliable} | `${case.shown}` | ${cell(ours.text, case)} | " +
                            "${cell(theirs.text500, case)} | ${if (sameText(ours.text, theirs.text500)) "yes" else "no"} |",
                    )
                }
            }
        }
        println()
        println(report)

        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "report.md").writeText(report)
            File(outDir, "results.jsonl").writeText(
                cases.joinToString("\n", postfix = "\n") { case ->
                    val result = results.getValue(case.id)
                    buildJsonObject {
                        put("case_id", case.id)
                        put("status", "completed")
                        putJsonObject("snapshots") { putJsonObject("500") { put("text", result.text) } }
                        put("outcome", outcomes[case.id])
                        putJsonObject("replay") {
                            put("word", result.word)
                            put("taken", result.taken)
                            put("capital", result.capital)
                            putJsonArray("earlier") { result.earlier.forEach { add(JsonPrimitive(it)) } }
                            put("taps", result.hadTaps)
                            put("ms", fmt("%.2f", millis.getValue(case.id)).toDouble())
                        }
                    }.toString()
                },
            )
        }

        assertEquals(cases.size, results.size, "every case must be replayed")
        assertTrue(results.values.all { it.text.endsWith(" ") }, "every replay must end with the Space it typed")
    }

    // The two halves of the replay that run on a clean checkout, so the seam and the editor model stay honest
    // without the project's files.

    @Test
    fun `the provider decides on the JVM from the shipped files`() {
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        val provider = LatinLanguageProvider(ShippedHost(prefs))
        fun taken(prefix: String, word: String): String? {
            val text = prefix + word
            val composing = EditorRange(prefix.length, text.length)
            val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
                .firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
        }
        assertEquals("the", taken("we read ", "teh"), "a listed English typo is corrected")
        assertNull(taken("say ", "hello"), "a dictionary word is left alone")
        assertEquals("I", provider.standaloneCapitalization("i", Subtype.DEFAULT))
    }

    @Test
    fun `the composing word is the one the editor reports`() {
        val expected = mapOf(
            "That is so fiunny" to "fiunny",
            "Sorry, but " to "",
            "The error is in main.py" to "main.py",
            "The error is in main." to "",
            "Yes of course, i'm" to "i'm",
            "Yes of course, i'" to "",
            "Follow us at @coffee_lab" to "coffee_lab",
            "Save the file as UTF-8" to "8",
            "I am learning C++" to "C++",
            "It is running on localhost:8080" to ":8080",
            "Update the app to v3.1" to "v3.1",
            "The change is in src/app.ts" to "app.ts",
            "The build is for x86_64" to "x86_64",
            "Is your phone on 5G" to "5G",
            "Mail it to jannis@example.com" to "jannis@example.com",
        )
        for ((text, word) in expected) assertEquals(word, DevSetReplay.composingWordOf(text), text)
    }

    // ── Classification, as benchmark/runner/score.py does it ─────────────────────────────────────────────

    private fun classify(case: Case, text: String?): String? {
        if (text == null) return null
        val full = case.acceptable.map { nfc(case.prefix + it + case.boundary) }.toSet()
        val unchanged = nfc(case.prefix + case.typed + case.boundary)
        val t = nfc(text)
        return if (case.intent == "correct") {
            when (t) {
                in full -> "fixed"
                unchanged -> "missed"
                else -> "wrong_replacement"
            }
        } else {
            if (t in full) "preserved" else "harmed"
        }
    }

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)

    private fun sameText(a: String?, b: String?) = a != null && b != null && nfc(a) == nfc(b)

    private fun rate(n: Int, d: Int) = if (d == 0) "0/0" else fmt("%d/%d (%.0f%%)", n, d, n * 100.0 / d)

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    private fun fmt(pattern: String, vararg args: Any?) = String.format(Locale.ROOT, pattern, *args)

    // ── The run compared with ───────────────────────────────────────────────────────────────────────────

    /** The first repetition of every case in a runner's `results.jsonl`, or in one an earlier replay wrote. */
    private fun readTrials(file: File): Map<String, Trial> {
        val out = LinkedHashMap<String, Trial>()
        for (line in file.readLines()) {
            if (line.isBlank()) continue
            val r = Json.parseToJsonElement(line).jsonObject
            if ((r["repetition"]?.jsonPrimitive?.intOrNull ?: 0) != 0) continue
            val snapshots = r["snapshots"] as? JsonObject
            fun snapshot(ms: String) = (snapshots?.get(ms) as? JsonObject)?.str("text")
            val status = r.str("status") ?: "completed"
            val why = buildList {
                if (status != "completed") add("status $status")
                if (r["timing_valid"]?.jsonPrimitive?.booleanOrNull == false) {
                    add("taps late (up to ${r.str("max_down_late_ms")} ms)")
                }
                if (r["input_matches"]?.jsonPrimitive?.booleanOrNull == false) {
                    add("text before Space was `${r.str("actual_input")}`")
                }
            }
            out[r.str("case_id")!!] = Trial(
                text500 = snapshot("500").takeIf { status == "completed" },
                text2000 = snapshot("2000"),
                unreliable = why.takeIf { it.isNotEmpty() }?.joinToString("; "),
            )
        }
        return out
    }

    /** What separates the replay's field from the reference's, in words; the cause is for a reader to find. */
    private fun difference(case: Case, ours: String, theirs: Trial): String {
        val asTyped = nfc(case.prefix + case.typed + case.boundary)
        val reference = theirs.text500 ?: return "the reference has no text"
        return when {
            sameText(ours, theirs.text2000) -> "the reference wrote this only after 500 ms"
            nfc(reference) == asTyped -> "the reference left the word as typed"
            nfc(ours) == asTyped -> "the replay left the word as typed"
            else -> "both changed the word, differently"
        }
    }

    private fun decision(result: DevSetReplay.Result) = buildList {
        add("word `${result.word}`")
        result.taken?.let { add("took `$it`") }
        result.capital?.let { add("capital `$it`") }
        if (result.earlier.isNotEmpty()) add("before Space: ${result.earlier.joinToString()}")
        add(if (result.hadTaps) "with taps" else "no taps")
    }.joinToString(", ")

    /** The part of a field after the case's prefix, quoted, so a table cell shows what Space wrote. */
    private fun cell(text: String?, case: Case): String = when {
        text == null -> "—"
        text.startsWith(case.prefix) -> "`${text.substring(case.prefix.length)}`"
        else -> "`$text`"
    }
}

private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
