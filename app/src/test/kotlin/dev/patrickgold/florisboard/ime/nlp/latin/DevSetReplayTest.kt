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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.PrintStream
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.math.MathContext
import java.text.Normalizer
import java.util.Locale
import kotlin.io.path.createTempDirectory
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Replays the benchmark's development cases through Dictate's real correction decision, and compares what
 * Space wrote with what an emulator run's field held 500 ms after Space (keyboards project, phase 3a).
 *
 * ### Why
 *
 * An emulator run of the development cases takes most of an hour: right for the one run that decides a phase,
 * far too slow to tune a decision on. [AutocorrectEvalTest] runs the decoder in seconds, but on single words
 * without a sentence around them. This runs the whole decision — [LatinLanguageProvider.suggest] with the
 * shipped data, the taps the runner makes, the Space path around it — case by case; [DevSetReplay] says
 * what is real and what is modelled.
 *
 * ### Inputs and outputs
 *
 * All from the keyboards project, so it skips without them, like [ContextCompletionEvalTest]:
 *
 *  - `replay.cases`: the cases, `benchmark/corpus/dev2-en-US.jsonl`; or a text file of correct sentences,
 *    `benchmark/corpus/clean-text-en-US.txt`, to count what Space changes in it ([typeCorrectTextWordByWord]);
 *    or a noisy-tap run's `results.jsonl`, to type its recorded taps again ([replayRecordedTaps]);
 *  - `replay.keymap`: the key map the run used, `benchmark/calibration/dictate_v2-keymap.json`;
 *  - `replay.compare`, optional: a results file to compare with — a run's `results.jsonl`, or the
 *    `results.jsonl` an earlier replay wrote, to see which cases a change moved. A `nocontext/results.jsonl`
 *    beside it is the reference for the cases typed with no words before;
 *  - `replay.out`, optional: a folder for this replay's `results.jsonl` and `report.md`, and `open-gate.jsonl`,
 *    the same cases with the corrector's confidence gate open (keyboards project, phase 3), and the same two
 *    files for the cases typed with no words before in `nocontext/`. Each result names the corrector's
 *    decision: its lead, the rule that chose it and its confidence;
 *  - `replay.quick`, optional: `true` keeps to the passes a phase's decision needs, and leaves out the open gate,
 *    the other strengths and the tuned numbers moved, which serve threshold tuning;
 *  - `replay.apostrophePairs` and `replay.cantWontAtSpace`, optional, in every mode: `false` turns the apostrophe
 *    pairs off; `true` has Space restore `can't` and `won't` as before them ([DevSetReplay.shippedTuning]);
 *  - `replay.batch`, instead of the others: a file of jobs, each with settings of its own, all run in one test
 *    ([replayBatch]).
 *
 * Run it with Gradle's `--rerun`: the task cannot see that a case or result file changed under the same name.
 *
 * Both columns of the comparison count the cases both sides have. A reference trial whose taps were late or
 * whose text before Space was not the one planned (`timing_valid` or `input_matches` false) does not show what
 * the decision does, so it is listed apart and counted only in the agreement over all compared trials.
 *
 * Besides the cases as written, the report shows (keyboards project, phase 3):
 *
 *  - the cases again with no words before, as the runner's `--context none` types them
 *    (`benchmark/runner/conditions.py`): each after the lead-in [NO_CONTEXT_LEAD_IN], leaving out the kinds
 *    of case whose right answer is the words before;
 *  - the share of the corrector's changes that are right against the confidence they had, which is how the
 *    thresholds were set, with and without words before;
 *  - each strength, and whether what a stricter one changes is part of what a looser one does;
 *  - each of the decision's tuned numbers moved by a quarter and a half either way, the rest as shipped.
 *
 * Outcomes are classified exactly as `benchmark/runner/score.py` does. No threshold is asserted on them:
 * later phases change the decision on purpose, and this stand is there to show what moved.
 */
class DevSetReplayTest {

    private class Case(
        val id: String,
        val prefix: String,
        val typed: String,
        val boundary: String,
        val intent: String,
        val category: String,
        val acceptable: List<String>,
        /**
         * The field before the boundary in a noisy-tap trial: the prefix and what the taps produced (phase 4a).
         * Leaving it is a miss, not a wrong word, and for a word to keep a slip the taps made is `noise_kept`.
         * With a continuation ([next]), the field before the final Space.
         */
        val noisyInput: String? = null,
        /**
         * The words typed after the boundary, then Space (keyboards project, phase 6), as the runner's `--next-words`
         * types them: a word may be revised once the next one is finished. Null for a case typed on its own.
         */
        val next: String? = null,
    ) {
        val shown get() = "$prefix[$typed]$boundary${next?.let { "$it " }.orEmpty()}".replace("\n", "\\n")

        /** The same case typed after [lead] instead of its own prefix, as the runner's `--context none` does. */
        fun after(lead: String) = Case(id, lead, typed, boundary, intent, category, acceptable, next = next)

        /** The same case as noisy taps typed it: [produced] after its prefix, [input] the field before Space. */
        fun typedAs(produced: String, input: String) =
            Case(id, prefix, produced, boundary, intent, category, acceptable, noisyInput = input, next = next)

        /** The same case followed by [words], as the runner's `--next-words` types it. */
        fun withNext(words: String) = Case(id, prefix, typed, boundary, intent, category, acceptable, next = words)

        companion object {
            fun of(json: JsonObject) = Case(
                id = json.str("id")!!,
                prefix = json.str("prefix")!!,
                typed = json.str("typed")!!,
                boundary = json.str("boundary")!!,
                intent = json.str("intent")!!,
                category = json.str("category")!!,
                acceptable = json.getValue("acceptable").jsonArray.map { it.jsonPrimitive.content },
            )
        }
    }

    /** One trial of the run compared with: the field 500 ms and 2 s after Space, and why it may not count. */
    private class Trial(val text500: String?, val text2000: String?, val unreliable: String?)

    /** One pass over the cases, with the time each took. */
    private class Pass(val results: Map<String, DevSetReplay.Result>, val millis: Map<String, Double>)

    /** One of the decision's tuned numbers: its name in [CorrectionReaders.Tuning], and how to scale it. */
    private class Tuned(
        val name: String,
        val valueOf: (CorrectionReaders.Tuning) -> Number,
        val scaled: (CorrectionReaders.Tuning, Double) -> CorrectionReaders.Tuning,
    )

    /** The replay with one tuned number moved: [factor] times its shipped value. */
    private class Moved(
        val tuned: Tuned,
        val factor: Double,
        val tuning: CorrectionReaders.Tuning,
        val main: Pass,
        val none: Pass,
    )

    @Test
    fun replayTheDevelopmentCases() {
        val casesFile = System.getProperty("replay.cases")?.let(::File)
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        // With continuations the cases are typed by [replayWithContinuations] instead (phase 6), and after a history by
        // [replayWithLearning] (phase 8).
        val otherMode = casesFile?.isFile == true && (casesFile.extension == "txt" || isRun(casesFile)) ||
            System.getProperty("replay.next") != null || System.getProperty("replay.learning") != null
        if (casesFile?.isFile != true || otherMode || keyMapFile?.isFile != true) {
            println("\n=== keyboards phase 3a · development-set replay ===")
            println("skipped: give -Dreplay.cases=<cases .jsonl> and -Dreplay.keymap=<key map .json>")
            return
        }
        val compareFile = System.getProperty("replay.compare")?.let(::File)?.takeIf { it.isFile }
        val outDir = System.getProperty("replay.out")?.let(::File)
        // Decision-only (keyboards project): the cases as written and with no words before, which a phase's decision
        // reads, and the checks on them, the repeat and the 2 % passes. The open gate, the other strengths and the
        // tuned numbers moved serve threshold tuning, and take most of the time.
        val quick = System.getProperty("replay.quick").toBoolean()

        val read = casesFile.readLines().filter { it.isNotBlank() }
            .map { Case.of(Json.parseToJsonElement(it).jsonObject) }
        // The replay types one word and presses Space. A case ended by another key, or one whose typed text is
        // several words, would be scored as something it is not, so it is left out and counted.
        val otherKey = read.filter { it.boundary != " " }
        val severalWords = read.filter { it.boundary == " " && ' ' in it.typed }
        val cases = read - (otherKey + severalWords).toSet()
        // The same words with no words before them to weigh (keyboards project, phase 3), as the runner's
        // `--context none` types them.
        val noneCases = cases.filter { it.category !in NEEDS_CONTEXT }.map { it.after(NO_CONTEXT_LEAD_IN) }
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        fun strength(level: AutoCorrectStrength) = runBlocking { prefs.correction.autoCorrectStrength.set(level) }

        var keyWidthPx = 0f
        var rowPitchPx = 0f
        var worstMisfitPx = 0f
        var contextReads = 0
        var setupNanos = 0L
        fun pass(replay: DevSetReplay, of: List<Case>): Pass {
            val results = LinkedHashMap<String, DevSetReplay.Result>()
            val millis = LinkedHashMap<String, Double>()
            for (case in of) {
                val caseStart = System.nanoTime()
                results[case.id] = replay.type(case.prefix, case.typed)
                millis[case.id] = (System.nanoTime() - caseStart) / 1e6
            }
            return Pass(results, millis)
        }

        val shipped = DevSetReplay.shippedTuning()
        val levels = listOf(AutoCorrectStrength.CAUTIOUS, AutoCorrectStrength.BALANCED, AutoCorrectStrength.AGGRESSIVE)
        lateinit var main: Pass
        lateinit var none: Pass
        lateinit var again: Pass
        lateinit var open: Pass
        lateinit var openNone: Pass
        val byStrength = LinkedHashMap<AutoCorrectStrength, Pair<Pass, Pass>>()
        val moved = ArrayList<Moved>()
        val strengthWas = prefs.correction.autoCorrectStrength.get()
        DevSetReplay(keyMap, prefs).use { replay ->
            // The word list and tables load on the first suggestion; timed apart from the cases.
            val start = System.nanoTime()
            replay.type("we read ", "tge")
            setupNanos = System.nanoTime() - start
            main = pass(replay, cases)
            none = pass(replay, noneCases)
            // The passes below share the provider, so the first is repeated last to show that none of them
            // left anything behind that changes a decision.
            if (!quick) {
                // With the confidence gate open (phase 3): every change the corrector would make, with how far its
                // lead was ahead, for the precision curves the thresholds are chosen from.
                replay.provider.tuning = shipped.copy(minConfidence = Double.NEGATIVE_INFINITY)
                open = pass(replay, cases)
                openNone = pass(replay, noneCases)
                replay.provider.tuning = shipped
                // At each strength: the readings and the rule are the same, only the threshold moves.
                try {
                    for (level in levels) {
                        strength(level)
                        byStrength[level] = if (level == strengthWas) {
                            main to none
                        } else {
                            pass(replay, cases) to pass(replay, noneCases)
                        }
                    }
                } finally {
                    strength(strengthWas)
                }
                // Each tuned number moved on its own, the rest as shipped: how much each result hangs on it.
                try {
                    for (tuned in TUNED.filter { it.valueOf(shipped).toDouble() != 0.0 }) {
                        for (factor in SENSITIVITY_FACTORS) {
                            val tuning = tuned.scaled(shipped, factor)
                            replay.provider.tuning = tuning
                            moved.add(Moved(tuned, factor, tuning, pass(replay, cases), pass(replay, noneCases)))
                        }
                    }
                } finally {
                    replay.provider.tuning = shipped
                }
            }
            again = pass(replay, cases)
            keyWidthPx = replay.keyWidthPx
            rowPitchPx = replay.rowPitchPx
            worstMisfitPx = replay.worstMisfitPx
            contextReads += replay.host.contextReads
        }
        val results = main.results
        // The same cases with every squared key distance 2 % shorter and 2 % longer: a text that moves rests on
        // a decision close enough to a threshold that the replay's geometry, or the emulator's, could tip it.
        fun scaled(scale: Double) = DevSetReplay(keyMap, prefs, scale).use { replay ->
            pass(replay, cases).results.also { contextReads += replay.host.contextReads }
        }
        val shorter = scaled(NEAR_THRESHOLD_SCALES.first())
        val longer = scaled(NEAR_THRESHOLD_SCALES.last())
        val nearThreshold = cases.filter { case ->
            val text = results.getValue(case.id).text
            shorter.getValue(case.id).text != text || longer.getValue(case.id).text != text
        }
        val earlier = cases.filter { results.getValue(it.id).earlier.isNotEmpty() }
        val unrepeated = cases.filter { again.results.getValue(it.id).text != results.getValue(it.id).text }

        val outcomes = cases.associate { it.id to classify(it, results.getValue(it.id).text) }
        val noneOutcomes = noneCases.associate { it.id to classify(it, none.results.getValue(it.id).text) }
        val reference = compareFile?.let(::readTrials)
        val noneFile = compareFile?.parentFile?.let { File(it, "nocontext/results.jsonl") }?.takeIf { it.isFile }
        val noneReference = noneFile?.let(::readTrials)
        val sawWordsBefore = noneCases.filter { none.results.getValue(it.id).decision?.hasContext == true }

        val report = buildString {
            appendLine("=== keyboards phase 3a · development-set replay ===")
            appendLine()
            appendLine("- Cases: ${cases.size} replayed from `${casesFile.name}`.")
            if (otherKey.isNotEmpty() || severalWords.isNotEmpty()) {
                appendLine(
                    "- Left out: ${otherKey.size} ended by a key other than Space, ${severalWords.size} whose typed " +
                        "text holds a space: ${(otherKey + severalWords).joinToString { it.id }}.",
                )
            }
            appendLine(
                fmt(
                    "- Keys: laid out as the emulator draws them at %.0f px and %d dpi, every key within %.1f px of its box " +
                        "in `%s`; the decoder measures in a key width of %.3f px, rows %.2f px apart.",
                    keyMap.imeRight - keyMap.imeLeft, keyMap.density, worstMisfitPx, keyMapFile.name, keyWidthPx, rowPitchPx,
                ),
            )
            appendLine(
                "- Settings: autocorrect ${onOff(prefs.suggestion.autoCorrect.get())}, strength " +
                    "${prefs.correction.autoCorrectStrength.get()}, auto-capitalisation " +
                    "${onOff(prefs.correction.autoCapitalization.get())}, multilingual typing " +
                    "${onOff(prefs.suggestion.multilingualTyping.get())}, word learning ${onOff(prefs.wordLearningIsOn)} " +
                    "with nothing learned, no personal words.",
            )
            if (quick) {
                appendLine(
                    "- Decision-only (`replay.quick`): the cases as written and with no words before, the repeat and " +
                        "the 2 % passes. Skipped, with their files: the confidence gate (`open-gate.jsonl`), the " +
                        "strengths and how much hangs on each tuned number.",
                )
            }
            val slowest = main.millis.maxByOrNull { it.value }
            appendLine(
                fmt(
                    "- Time: %d cases in %.1f s, after %.1f s loading the word list and tables; slowest case %.0f ms (%s).",
                    cases.size, main.millis.values.sum() / 1e3, setupNanos / 1e9, slowest?.value ?: 0.0, slowest?.key,
                ),
            )
            appendLine("- Reads that went around the provider's host: $contextReads.")
            appendLine(
                "- The same provider, after every other pass, wrote another text for ${unrepeated.size} cases" +
                    (if (unrepeated.isEmpty()) "." else ": ${unrepeated.joinToString { it.id }}."),
            )
            if (compareFile != null) {
                appendLine("- Reference: `${compareFile.parentFile?.name}/${compareFile.name}`, the field 500 ms after Space.")
            }
            appendLine()
            appendComparison(cases, results, outcomes, reference)

            appendLine()
            appendLine(
                "Decisions within 2 % of a threshold (${nearThreshold.size}): the text moves when every squared key " +
                    "distance is 2 % shorter or longer.",
            )
            appendLine()
            appendLine("| Case | Prefix + [typed] | Replay | 2 % shorter | 2 % longer |" + if (reference != null) " Reference |" else "")
            appendLine("| --- | --- | --- | --- | --- |" + if (reference != null) " --- |" else "")
            for (case in nearThreshold) {
                appendLine(
                    "| ${case.id} | `${case.shown}` | ${cell(results.getValue(case.id).text, case)} | " +
                        "${cell(shorter.getValue(case.id).text, case)} | ${cell(longer.getValue(case.id).text, case)} |" +
                        (reference?.let { " ${cell(it[case.id]?.text500, case)} |" }.orEmpty()),
                )
            }

            appendLine()
            appendLine("## With no words before (phase 3)")
            appendLine()
            appendLine(
                "- Cases: ${noneCases.size} of the ${cases.size}, each typed after `$NO_CONTEXT_LEAD_IN` as the " +
                    "runner's `--context none` types them. Left out: the ${cases.size - noneCases.size} whose right " +
                    "answer is the words before (${NEEDS_CONTEXT.joinToString()}).",
            )
            appendLine(
                "- Corrector decisions that saw a word before all the same: ${sawWordsBefore.size}" +
                    (if (sawWordsBefore.isEmpty()) "." else ": ${sawWordsBefore.joinToString { it.id }}."),
            )
            if (noneFile != null) {
                appendLine("- Reference: `${noneFile.parentFile?.parentFile?.name}/nocontext/${noneFile.name}`.")
            }
            appendLine()
            appendComparison(noneCases, none.results, noneOutcomes, noneReference)

            if (!quick) {
                appendLine()
                appendLine("## The confidence gate (phase 3)")
                appendLine()
                fun marks(hasContext: Boolean) = levels.map { it.name to shipped.threshold(it, hasContext) }
                appendConfidenceCurve(
                    "With words before: the decisions of the cases as written that had a word before to weigh.",
                    cases, open.results, { it.hasContext }, marks(hasContext = true),
                )
                appendLine()
                appendConfidenceCurve(
                    "With no words before: the decisions of the cases typed after `$NO_CONTEXT_LEAD_IN`.",
                    noneCases, openNone.results, { !it.hasContext }, marks(hasContext = false),
                )
                appendLine()
                appendStrengths(cases, noneCases, levels, byStrength, shipped)
                appendLine()
                appendSensitivity(cases, noneCases, shipped, main, none, moved)
            }

            appendLine()
            appendLine(
                "Corrections taken at a mark before Space (${earlier.size}), unverified against the device: the replay " +
                    "writes the fix over the word, without the space a committed candidate may bring along.",
            )
            appendLine()
            appendLine("| Case | Prefix + [typed] | Before Space | Replay |" + if (reference != null) " Reference |" else "")
            appendLine("| --- | --- | --- | --- |" + if (reference != null) " --- |" else "")
            for (case in earlier) {
                val ours = results.getValue(case.id)
                appendLine(
                    "| ${case.id} | `${case.shown}` | ${ours.earlier.joinToString()} | ${cell(ours.text, case)} |" +
                        (reference?.let { " ${cell(it[case.id]?.text500, case)} |" }.orEmpty()),
                )
            }
        }
        println()
        println(report)

        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "report.md").writeText(report)
            writeResults(File(outDir, "results.jsonl"), cases, main, outcomes, nearThreshold.toSet())
            val noneDir = File(outDir, "nocontext").apply { mkdirs() }
            writeResults(File(noneDir, "results.jsonl"), noneCases, none, noneOutcomes, nearThreshold = null)
            if (quick) {
                // Not computed, so an open gate left in the folder by an earlier replay must not pass for this one's.
                File(outDir, "open-gate.jsonl").delete()
                File(noneDir, "open-gate.jsonl").delete()
            } else {
                writeOpenGate(File(outDir, "open-gate.jsonl"), cases, open)
                writeOpenGate(File(noneDir, "open-gate.jsonl"), noneCases, openNone)
            }
        }

        assertEquals(cases.size, results.size, "every case must be replayed")
        assertEquals(
            0, contextReads, "a read went around LatinLanguageProvider.Host, so the replay saw it fail as empty data",
        )
        assertEquals(emptyList(), unrepeated.map { it.id }, "a pass left something behind in the provider")
        assertEquals(emptyList(), sawWordsBefore.map { it.id }, "the provider read a word before `$NO_CONTEXT_LEAD_IN`")
        if (!quick) {
            for ((label, pick) in listOf<Pair<String, (Pair<Pass, Pass>) -> Pass>>(
                "as written" to { it.first },
                "with none before" to { it.second },
            )) {
                val taken = levels.map { level -> takenBy(pick(byStrength.getValue(level))) }
                assertTrue(nests(taken), "$label: a stricter strength took a correction a looser one did not")
            }
        }
    }

    /**
     * Correct text typed word by word (keyboards project, phase 3). With `replay.cases` naming a text file of
     * one sentence a line, every word is typed at the runner's tap points after the sentence up to it, with its
     * own capitals and marks, and ended with Space; the marks after a word are left out, as Space takes their
     * place. A word Space changes in any way, its case included, is damage: what autocorrect costs on text that
     * needed nothing, which the development cases, chosen for their typos, only sample. Writes `damage.md` and
     * `damage.jsonl` to `replay.out`.
     */
    @Test
    fun typeCorrectTextWordByWord() {
        val textFile = System.getProperty("replay.cases")?.let(::File)?.takeIf { it.isFile && it.extension == "txt" }
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        // Sentence by sentence, the same text is typed by [typeCorrectTextSentenceBySentence] instead (phase 6).
        if (textFile == null || keyMapFile?.isFile != true || System.getProperty("replay.sentences") != null) {
            println("\n=== keyboards phase 3 · correct text typed word by word ===")
            println("skipped: give -Dreplay.cases=<text .txt> and -Dreplay.keymap=<key map .json>")
            return
        }
        val outDir = System.getProperty("replay.out")?.let(::File)

        class Word(val sentence: String, val prefix: String, val typed: String)
        val sentences = textFile.readLines().filter { it.isNotBlank() }
        val words = sentences.flatMap { sentence ->
            Regex("\\S+").findAll(sentence).mapNotNull { token ->
                // Marks before a word stay in the text before it; the marks after it are where Space goes.
                val lead = token.value.takeWhile { !it.isLetterOrDigit() }
                val typed = token.value.drop(lead.length).dropLastWhile { !it.isLetterOrDigit() }
                if (typed.isEmpty()) null else Word(sentence, sentence.substring(0, token.range.first) + lead, typed)
            }.toList()
        }
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        var contextReads = 0
        val start = System.nanoTime()
        val results = DevSetReplay(keyMap, prefs).use { replay ->
            words.map { replay.type(it.prefix, it.typed) }.also { contextReads = replay.host.contextReads }
        }
        val seconds = (System.nanoTime() - start) / 1e9

        fun written(i: Int) = results[i].text.removePrefix(words[i].prefix).removeSuffix(" ")
        // A change of case alone is a capital, whichever rule wrote it; two words for one, a split (phase 7); anything
        // else is a correction.
        fun by(i: Int) = when {
            written(i).equals(words[i].typed, ignoreCase = true) -> "a capital"
            ' ' in written(i) -> "a split"
            else -> "a correction"
        } + (if (results[i].earlier.isNotEmpty()) " at a mark before Space" else " at Space")
        val damaged = words.indices.filter { results[it].text != words[it].prefix + words[it].typed + " " }
        val report = buildString {
            appendLine("=== keyboards phase 3 · correct text typed word by word ===")
            appendLine()
            appendLine(
                fmt(
                    "- Text: `%s`, %d sentences, %d words typed in %.1f s; tokens without a letter or digit left out.",
                    textFile.name, sentences.size, words.size, seconds,
                ),
            )
            appendLine(
                "- Settings: autocorrect ${onOff(prefs.suggestion.autoCorrect.get())}, strength " +
                    "${prefs.correction.autoCorrectStrength.get()}, auto-capitalisation " +
                    "${onOff(prefs.correction.autoCapitalization.get())}, nothing learned, no personal words.",
            )
            appendLine("- Reads that went around the provider's host: $contextReads.")
            appendLine(
                fmt(
                    "- Damaged: %d words, %.2f per 1,000. %s.",
                    damaged.size, damaged.size * 1000.0 / words.size,
                    damaged.groupingBy { by(it) }.eachCount().entries.sortedByDescending { it.value }
                        .joinToString("; ") { (by, n) ->
                            fmt("%d by %s (%.2f per 1,000)", n, by, n * 1000.0 / words.size)
                        }
                        .ifEmpty { "None" },
                ),
            )
            appendLine()
            appendLine("| Sentence | Typed | Written | By |")
            appendLine("| --- | --- | --- | --- |")
            for (i in damaged) {
                appendLine("| ${words[i].sentence} | `${words[i].typed}` | `${written(i)}` | ${by(i)} |")
            }
        }
        println()
        println(report)
        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "damage.md").writeText(report)
            File(outDir, "damage.jsonl").writeText(
                words.indices.joinToString("\n", postfix = "\n") { i ->
                    val r = results[i]
                    buildJsonObject {
                        put("prefix", words[i].prefix)
                        put("typed", words[i].typed)
                        put("written", written(i))
                        put("damaged", i in damaged)
                        put("taken", r.taken)
                        put("capital", r.capital)
                        putJsonArray("earlier") { r.earlier.forEach { add(JsonPrimitive(it)) } }
                        // The corrector's decision, when it weighed the word: phase 4a's rules 8 and 9 are bars on it.
                        r.decision?.let { put("decision", decisionJson(it)) }
                    }.toString()
                },
            )
        }
        assertEquals(0, contextReads, "a read went around LatinLanguageProvider.Host, so the replay saw it fail as empty data")
    }

    /**
     * An emulator run's noisy taps typed again (keyboards project, phase 4a). With `replay.cases` naming the
     * `results.jsonl` of a run made with `--taps tsi`, beside its `manifest.json`, each case is typed the way the
     * device read the run's taps: the letters it produced, each tapped at the screen point the finger landed on.
     * Then Space, and the field is compared with the one the run held 500 ms after Space. The cases come from the
     * file the manifest names, under its context condition.
     *
     * Scored as `benchmark/runner/score.py` scores noisy runs: leaving what the taps produced is a miss, and a
     * slip they made in a word to keep, left alone, is `noise_kept` rather than harm. A trial whose field before
     * the word was not the case's prefix, or whose letters do not match its taps one for one, is set aside.
     * Writes `results.jsonl` and `report.md` to `replay.out`.
     */
    @Test
    fun replayRecordedTaps() {
        val runFile = System.getProperty("replay.cases")?.let(::File)?.takeIf { it.isFile && isRun(it) }
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        if (runFile == null || keyMapFile?.isFile != true) {
            println("\n=== keyboards phase 4a · recorded taps typed again ===")
            println("skipped: give -Dreplay.cases=<a noisy-tap run's results.jsonl> and -Dreplay.keymap=<key map>")
            return
        }
        val outDir = System.getProperty("replay.out")?.let(::File)
        val manifest = Json.parseToJsonElement(File(runFile.parentFile, "manifest.json").readText()).jsonObject
        val casesFile = File(manifest.getValue("cases").jsonObject.str("path")!!)
        val noContext = (manifest["context"] as? JsonObject)?.str("mode") == "none"
        // A run with `--next-words` typed a continuation after each case (phase 6): the replay types it too.
        val nextWords = (manifest["next_words"] as? JsonObject)?.str("path")?.let { readContinuations(File(it)) }
        val cases = casesFile.readLines().filter { it.isNotBlank() }
            .map { Case.of(Json.parseToJsonElement(it).jsonObject) }
            .filter { !noContext || it.category !in NEEDS_CONTEXT }
            .map { if (noContext) it.after(NO_CONTEXT_LEAD_IN) else it }
            .mapNotNull { case -> if (nextWords == null) case else nextWords[case.id]?.let(case::withNext) }
            .associateBy { it.id }

        /** One trial typed again: its words as the taps produced them, each with the taps of its letters. */
        class Typing(val case: Case, val words: List<Pair<String, List<Pair<Float, Float>>>>)
        val typings = ArrayList<Typing>()
        val setAside = LinkedHashMap<String, String>()
        for (line in runFile.readLines()) {
            if (line.isBlank()) continue
            val trial = Json.parseToJsonElement(line).jsonObject
            val repetition = trial["repetition"]?.jsonPrimitive?.intOrNull ?: 0
            if (repetition != 0 || trial.str("status") != "completed") continue
            val case = trial.str("case_id")?.let(cases::get) ?: continue
            val input = trial.str("actual_input")
            val taps = (trial["tap_offsets"] as? JsonArray)?.map { tap ->
                tap.jsonObject.let { it.getValue("x").jsonPrimitive.float to it.getValue("y").jsonPrimitive.float }
            }
            val produced = input?.removePrefix(case.prefix)
            // The words the taps produced: the case's own, then those of its continuation.
            val words = produced?.split(' ').orEmpty()
            val planned = 1 + (case.next?.split(' ')?.size ?: 0)
            when {
                input == null || taps == null -> setAside[case.id] = "no recorded taps"
                case.boundary != " " -> setAside[case.id] = "ended by `${case.boundary}`, not Space"
                !input.startsWith(case.prefix) -> setAside[case.id] = "the field before the word was `$input`"
                produced.isNullOrEmpty() || words.size != planned || words.any { it.isEmpty() } ->
                    setAside[case.id] = "the taps gave `$produced`"
                produced.count { it.isLetter() } != taps.size ->
                    setAside[case.id] = "${taps.size} letter taps gave `$produced`"
                else -> {
                    var used = 0
                    val tapped = words.map { word ->
                        val letters = word.count { it.isLetter() }
                        (word to taps.subList(used, used + letters)).also { used += letters }
                    }
                    typings.add(Typing(case.typedAs(words.first(), input), tapped))
                }
            }
        }

        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        var contextReads = 0
        val results = LinkedHashMap<String, DevSetReplay.Result>()
        val millis = LinkedHashMap<String, Double>()
        DevSetReplay(keyMap, prefs).use { replay ->
            for (typing in typings) {
                val start = System.nanoTime()
                results[typing.case.id] = typeStretch(replay, typing.case.prefix, typing.words)
                millis[typing.case.id] = (System.nanoTime() - start) / 1e6
            }
            contextReads = replay.host.contextReads
        }
        val typed = typings.map { it.case }
        val outcomes = typed.associate { it.id to classify(it, results.getValue(it.id).text) }
        val report = buildString {
            appendLine("=== keyboards phase 4a · recorded taps typed again ===")
            appendLine()
            appendLine(
                "- Run: `${runFile.parentFile.name}`, ${typed.size} trials typed again from `${casesFile.name}`" +
                    (if (noContext) " with no word before" else "") + ".",
            )
            val asideList = setAside.entries.joinToString { "${it.key} (${it.value})" }
            appendLine("- Set aside: ${setAside.size}" + (if (setAside.isEmpty()) "." else ": $asideList."))
            appendLine("- Taps changed the word in ${typed.count { it.typed != cases.getValue(it.id).typed }} trials.")
            appendLine("- Reads that went around the provider's host: $contextReads.")
            appendLine("- Reference: the run itself, the field 500 ms after Space.")
            appendLine()
            appendComparison(typed, results, outcomes, readTrials(runFile))
        }
        println()
        println(report)
        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "report.md").writeText(report)
            writeResults(File(outDir, "results.jsonl"), typed, Pass(results, millis), outcomes, nearThreshold = null)
        }
        assertEquals(
            0, contextReads, "a read went around LatinLanguageProvider.Host, so the replay saw it fail as empty data",
        )
    }

    /**
     * The development cases with a continuation (keyboards project, phase 6). With `replay.next` naming a file of
     * `{case id: {"next": "..."}}` (`benchmark/corpus/source/continuations-dev2.json`), each case is typed as the
     * runner's `--next-words` types it — its word, then each word of the continuation, every one ended with Space — so
     * that a word can be revised once the next one is finished. Scored as `score.py` scores such a run: the whole
     * field, which should read the prefix, the intended word, the boundary, the continuation and the final Space. The
     * cases are typed again after [NO_CONTEXT_LEAD_IN] as for [replayTheDevelopmentCases]. Writes `results.jsonl` and
     * `report.md` to `replay.out`, and both for the cases with no words before to `nocontext/`; `replay.compare` names
     * a run with continuations to compare with.
     */
    @Test
    fun replayWithContinuations() {
        val casesFile = System.getProperty("replay.cases")?.let(::File)
            ?.takeIf { it.isFile && it.extension == "jsonl" && !isRun(it) }
        val nextFile = System.getProperty("replay.next")?.let(::File)
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        if (casesFile == null || nextFile?.isFile != true || keyMapFile?.isFile != true) {
            println("\n=== keyboards phase 6 · development cases with continuations ===")
            println("skipped: give -Dreplay.cases=<cases>, -Dreplay.next=<continuations> and -Dreplay.keymap=<key map>")
            return
        }
        val compareFile = System.getProperty("replay.compare")?.let(::File)?.takeIf { it.isFile }
        val outDir = System.getProperty("replay.out")?.let(::File)
        val nextWords = readContinuations(nextFile)
        val read = casesFile.readLines().filter { it.isNotBlank() }
            .map { Case.of(Json.parseToJsonElement(it).jsonObject) }
        val cases = read.filter { it.boundary == " " && ' ' !in it.typed }
            .mapNotNull { case -> nextWords[case.id]?.let(case::withNext) }
        val noneCases = cases.filter { it.category !in NEEDS_CONTEXT }.map { it.after(NO_CONTEXT_LEAD_IN) }
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

        fun pass(replay: DevSetReplay, of: List<Case>): Pass {
            val results = LinkedHashMap<String, DevSetReplay.Result>()
            val millis = LinkedHashMap<String, Double>()
            for (case in of) {
                val start = System.nanoTime()
                val words = listOf(case.typed) + case.next.orEmpty().split(' ').filter { it.isNotEmpty() }
                results[case.id] = typeStretch(replay, case.prefix, words.map { it to null })
                millis[case.id] = (System.nanoTime() - start) / 1e6
            }
            return Pass(results, millis)
        }

        var contextReads = 0
        lateinit var main: Pass
        lateinit var none: Pass
        DevSetReplay(keyMap, prefs).use { replay ->
            replay.type("we read ", "tge") // the word list and tables load on the first suggestion
            main = pass(replay, cases)
            none = pass(replay, noneCases)
            contextReads = replay.host.contextReads
        }
        val outcomes = cases.associate { it.id to classify(it, main.results.getValue(it.id).text) }
        val noneOutcomes = noneCases.associate { it.id to classify(it, none.results.getValue(it.id).text) }
        val reference = compareFile?.let(::readTrials)
        val noneFile = compareFile?.parentFile?.let { File(it, "nocontext/results.jsonl") }?.takeIf { it.isFile }
        val report = buildString {
            appendLine("=== keyboards phase 6 · development cases with continuations ===")
            appendLine()
            appendLine(
                "- Cases: ${cases.size} of ${read.size} from `${casesFile.name}`, each followed by its words from " +
                    "`${nextFile.name}` and Space; left out: ${read.size - cases.size} (another boundary, a space " +
                    "in the typed text, or no continuation).",
            )
            appendLine("- Reads that went around the provider's host: $contextReads.")
            if (compareFile != null) appendLine("- Reference: `${compareFile.parentFile?.name}/${compareFile.name}`.")
            val passes = listOf(Triple("as written", cases, main), Triple("no words before", noneCases, none))
            for ((label, of, pass) in passes) {
                val revised = of.filter { pass.results.getValue(it.id).revised != null }
                val list = revised.joinToString { "${it.id} (${pass.results.getValue(it.id).revised})" }
                appendLine("- Revisions $label: ${revised.size}" + if (revised.isEmpty()) "." else ": $list.")
            }
            appendLine()
            appendComparison(cases, main.results, outcomes, reference)
            appendLine()
            appendLine("## With no words before")
            appendLine()
            appendComparison(noneCases, none.results, noneOutcomes, noneFile?.let(::readTrials))
        }
        println()
        println(report)
        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "report.md").writeText(report)
            writeResults(File(outDir, "results.jsonl"), cases, main, outcomes, nearThreshold = null)
            val noneDir = File(outDir, "nocontext").apply { mkdirs() }
            writeResults(File(noneDir, "results.jsonl"), noneCases, none, noneOutcomes, nearThreshold = null)
        }
        assertEquals(
            0, contextReads, "a read went around LatinLanguageProvider.Host, so the replay saw it fail as empty data",
        )
    }

    /**
     * Correct text typed sentence by sentence (keyboards project, phase 6). With `replay.sentences` set and
     * `replay.cases` naming a text file of one sentence a line, every sentence is typed into an empty field word after
     * word, each word with its marks and ended with Space, so that a word can be revised once the next one is
     * finished. With `replay.taps` naming a noisy-tap run of the same text — one trial per word, `clean-SSSS-WW` for
     * the line and the word, beside a `manifest.json` that names its cases — each word is typed as its taps produced
     * it, at the points they landed.
     *
     * At the end each word's text is compared with the one meant. A word the taps typed right that reads otherwise is
     * damage; a word the taps changed was put right, left as the taps made it, or changed into a third word. Every
     * revision is listed with what it did. Writes `sentences.md` and `sentences.jsonl` to `replay.out`.
     */
    @Test
    fun typeCorrectTextSentenceBySentence() {
        val textFile = System.getProperty("replay.cases")?.let(::File)?.takeIf { it.isFile && it.extension == "txt" }
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        if (System.getProperty("replay.sentences") == null || textFile == null || keyMapFile?.isFile != true) {
            println("\n=== keyboards phase 6 · correct text typed sentence by sentence ===")
            println("skipped: give -Dreplay.sentences=true, -Dreplay.cases=<text .txt> and -Dreplay.keymap=<key map>")
            return
        }
        val tapsFile = System.getProperty("replay.taps")?.let(::File)?.takeIf { it.isFile && isRun(it) }
        val outDir = System.getProperty("replay.out")?.let(::File)

        // The noisy taps, by trial: the field before the word, what the taps produced and where they landed.
        class Tapped(val prefix: String, val produced: String, val taps: List<Pair<Float, Float>>)
        val tapped = HashMap<String, Tapped>()
        if (tapsFile != null) {
            val manifest = Json.parseToJsonElement(File(tapsFile.parentFile, "manifest.json").readText()).jsonObject
            val prefixes = File(manifest.getValue("cases").jsonObject.str("path")!!).readLines()
                .filter { it.isNotBlank() }
                .map { Json.parseToJsonElement(it).jsonObject }
                .associate { it.str("id")!! to it.str("prefix")!! }
            for (line in tapsFile.readLines()) {
                if (line.isBlank()) continue
                val trial = Json.parseToJsonElement(line).jsonObject
                val id = trial.str("case_id") ?: continue
                val prefix = prefixes[id] ?: continue
                val input = trial.str("actual_input")?.takeIf { it.startsWith(prefix) } ?: continue
                val taps = (trial["tap_offsets"] as? JsonArray)?.map { tap ->
                    tap.jsonObject.let { it.getValue("x").jsonPrimitive.float to it.getValue("y").jsonPrimitive.float }
                } ?: continue
                tapped[id] = Tapped(prefix, input.removePrefix(prefix), taps)
            }
        }

        /** One token of a sentence: as meant, as typed, the taps of its letters, and whether it holds a word. */
        class Token(val meant: String, val typed: String, val taps: List<Pair<Float, Float>>?, val isWord: Boolean)
        val sentences = textFile.readLines().withIndex().filter { it.value.isNotBlank() }.map { (s, sentence) ->
            sentence to Regex("\\S+").findAll(sentence).withIndex().map { (w, match) ->
                val token = match.value
                val isWord = token.any { it.isLetterOrDigit() }
                val trial = tapped[fmt("clean-%04d-%02d", s, w)]
                // Where the trial's word starts in the token, after the marks its prefix took in. The taps only ever
                // land on another key, so what they produced is as long as the word meant.
                val at = trial?.prefix?.length?.minus(match.range.first)
                if (trial == null || at == null || at < 0 || at + trial.produced.length > token.length ||
                    trial.produced.count { it.isLetter() } != trial.taps.size
                ) {
                    Token(token, token, null, isWord)
                } else {
                    val typed = token.substring(0, at) + trial.produced + token.substring(at + trial.produced.length)
                    Token(token, typed, trial.taps, isWord)
                }
            }.toList()
        }

        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        var contextReads = 0
        val start = System.nanoTime()
        /**
         * A sentence as it stands at the end, the revisions made in it, by the token each one changed, and the words
         * Space kept while the strip offered another first, by token.
         */
        class Typed(
            val finalTokens: List<String>?,
            val text: String,
            val revisedAt: Map<Int, String>,
            val stripAt: Map<Int, String>,
        )
        val typed = DevSetReplay(keyMap, prefs).use { replay ->
            sentences.map { (_, tokens) ->
                val stretch = replay.stretch("")
                val revisedAt = HashMap<Int, String>()
                val stripAt = HashMap<Int, String>()
                // How many words each token left: two where it was split in two (phase 7), so that one more space
                // stands after it than it was typed with.
                val pieces = IntArray(tokens.size)
                tokens.forEachIndexed { k, token ->
                    val spaces = stretch.text.count { it == ' ' }
                    val result = stretch.word(token.typed, token.taps)
                    pieces[k] = stretch.text.count { it == ' ' } - spaces
                    // A revision at a word's end changes the word right before it, the only one it can reach.
                    result.revised?.let { revisedAt[k - 1] = it }
                    result.stripFirst?.takeIf { result.taken == null && !it.equals(result.word, ignoreCase = true) }
                        ?.let { stripAt[k] = it }
                }
                val words = stretch.text.removeSuffix(" ").split(' ')
                var at = 0
                val final = if (words.size != pieces.sum()) {
                    null
                } else {
                    pieces.map { n -> words.subList(at, at + n).joinToString(" ").also { at += n } }
                }
                Typed(final, stretch.text, revisedAt, stripAt)
            }.also { contextReads = replay.host.contextReads }
        }
        val seconds = (System.nanoTime() - start) / 1e9

        // Each word's outcome: as `score.py` names them for a word to keep, with `put right` for a slip the taps made
        // that the keyboard undid.
        val outcomeCounts = sortedMapOf<String, Int>()
        val tokensTyped = sentences.sumOf { (_, tokens) -> tokens.count { it.isWord } }
        val unaligned = typed.count { it.finalTokens == null }
        class Changed(
            val sentence: String,
            val token: Token,
            val written: String,
            val outcome: String,
            val by: String,
        ) {
            /** A word typed right, changed by the keyboard. */
            val damaged get() = outcome == "harmed" && token.typed == token.meant
        }
        val changed = ArrayList<Changed>()
        for ((i, pair) in sentences.withIndex()) {
            val (sentence, tokens) = pair
            val final = typed[i].finalTokens ?: continue
            for ((k, token) in tokens.withIndex()) {
                if (!token.isWord) continue
                val written = final[k]
                val tapsChanged = token.typed != token.meant
                val outcome = when {
                    written == token.meant -> if (tapsChanged) "put right" else "preserved"
                    tapsChanged && written == token.typed -> "noise_kept"
                    else -> "harmed"
                }
                outcomeCounts[outcome] = (outcomeCounts[outcome] ?: 0) + 1
                val revision = typed[i].revisedAt[k]
                if (written != token.typed || revision != null) {
                    val by = revision?.let { "revised ($it)" }
                        ?: if (' ' in written) "split at its end" else "at its end"
                    changed.add(Changed(sentence, token, written, outcome, by))
                }
            }
        }
        val revisions = changed.filter { it.by.startsWith("revised") }
        fun per100(n: Int) = n * 100.0 / tokensTyped
        val report = buildString {
            appendLine("=== keyboards phase 6 · correct text typed sentence by sentence ===")
            appendLine()
            appendLine(
                fmt(
                    "- Text: `%s`, %d sentences, %d words%s, typed in %.1f s; %d sentences whose words did not " +
                        "line up at the end, left out of the counts.",
                    textFile.name, sentences.size, tokensTyped,
                    tapsFile?.let { " with the noisy taps of `${it.parentFile?.name}`" } ?: " at the key map's points",
                    seconds, unaligned,
                ),
            )
            appendLine("- Reads that went around the provider's host: $contextReads.")
            for ((outcome, n) in outcomeCounts) appendLine(fmt("- %s: %d (%.2f per 100 words).", outcome, n, per100(n)))
            appendLine(
                fmt(
                    "- Revisions: %d (%.2f per 100 words): %d put a slip right, %d damaged a word typed right, " +
                        "%d other.",
                    revisions.size, per100(revisions.size), revisions.count { it.outcome == "put right" },
                    revisions.count { it.damaged }, revisions.count { it.outcome != "put right" && !it.damaged },
                ),
            )
            val splits = changed.filter { it.by.startsWith("split") }
            appendLine(
                fmt(
                    "- Words split in two (phase 7): %d (%.2f per 100 words): %d damaged a word typed right, %d other.",
                    splits.size, per100(splits.size), splits.count { it.damaged }, splits.count { !it.damaged },
                ),
            )
            val stripLeads = typed.sumOf { it.stripAt.size }
            appendLine(
                fmt(
                    "- Words Space kept while the strip put another word first: %d (%.2f per 100 words).",
                    stripLeads, per100(stripLeads),
                ),
            )
            appendLine()
            appendLine("| Sentence | Meant | Typed | Written | Outcome | By |")
            appendLine("| --- | --- | --- | --- | --- | --- |")
            for (c in changed.filter { it.outcome == "harmed" || it.by != "at its end" }) {
                val words = "`${c.token.meant}` | `${c.token.typed}` | `${c.written}`"
                appendLine("| ${c.sentence} | $words | ${c.outcome} | ${c.by} |")
            }
        }
        println()
        println(report)
        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "sentences.md").writeText(report)
            File(outDir, "sentences.jsonl").writeText(
                sentences.indices.joinToString("\n", postfix = "\n") { i ->
                    buildJsonObject {
                        put("sentence", sentences[i].first)
                        put("typed", sentences[i].second.joinToString(" ") { it.typed })
                        put("written", typed[i].text.removeSuffix(" "))
                        putJsonObject("revised") { typed[i].revisedAt.forEach { (k, r) -> put("$k", r) } }
                        putJsonObject("strip") { typed[i].stripAt.forEach { (k, first) -> put("$k", first) } }
                    }.toString()
                },
            )
        }
        assertEquals(
            0, contextReads, "a read went around LatinLanguageProvider.Host, so the replay saw it fail as empty data",
        )
    }

    /**
     * The strip while correct text is typed (keyboards project, phase 6). With `replay.sentences` set, `replay.cases`
     * naming a text file of one sentence a line and no `replay.taps`, every word of two letters or more is asked for
     * suggestions at each of its letters from the second on, after the sentence before it as meant, as the keyboard
     * asks while a word is typed. Each time, the strip's first word is compared with the one a provider without
     * real-word partners puts first: where they differ, the strip leads with a partner of the letters typed so far
     * ([RealWords.leadAtSpace]). Counted in mid-word, where the user has more letters to type, and on the whole word,
     * as Space finds it. Writes `strip-while-typing.md` to `replay.out`.
     */
    @Test
    fun stripLeadsWhileTyping() {
        val textFile = System.getProperty("replay.cases")?.let(::File)?.takeIf { it.isFile && it.extension == "txt" }
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        if (System.getProperty("replay.sentences") == null || System.getProperty("replay.taps") != null ||
            textFile == null || keyMapFile?.isFile != true
        ) {
            println("\n=== keyboards phase 6 · the strip while correct text is typed ===")
            println("skipped: give -Dreplay.sentences=true, -Dreplay.cases=<text .txt> and -Dreplay.keymap=<key map>")
            return
        }
        val outDir = System.getProperty("replay.out")?.let(::File)
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        val sentences = textFile.readLines().filter { it.isNotBlank() }
        var asked = 0
        var words = 0
        val midWord = HashMap<String, Int>()
        val wholeWord = HashMap<String, Int>()
        DevSetReplay(keyMap, prefs).use { replay ->
            val on = replay.provider
            val off = LatinLanguageProvider(replay.host).apply {
                tuning = on.tuning.copy(realWordTypedMinFreq = Int.MAX_VALUE)
                // With the apostrophe pairs' tables, as `on` has them, so that only phase 6 tells the two strips apart.
                runBlocking { readApostropheTables().join() }
            }
            fun first(provider: LatinLanguageProvider, content: EditorContent) = runBlocking {
                provider.suggest(replay.subtype, content, provider.maxCandidates, true, true)
            }.firstOrNull()?.text?.toString()
            for (sentence in sentences) {
                for (match in Regex("[\\p{L}']+").findAll(sentence)) {
                    val word = match.value
                    if (word.count { it.isLetter() } < 2) continue
                    words++
                    for (letters in 2..word.length) {
                        val text = sentence.substring(0, match.range.first + letters)
                        val composing = EditorRange(match.range.first, text.length)
                        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
                        asked++
                        val lead = first(on, content)
                        if (lead == null || lead == first(off, content)) continue
                        val key = "${word.take(letters)}→$lead"
                        val counts = if (letters < word.length) midWord else wholeWord
                        counts[key] = (counts[key] ?: 0) + 1
                    }
                }
            }
        }
        fun per100(n: Int) = n * 100.0 / words
        fun list(counts: Map<String, Int>) = counts.entries.sortedWith(compareBy({ -it.value }, { it.key }))
            .joinToString(", ") { (key, n) -> if (n > 1) "$key ×$n" else key }
        val report = buildString {
            appendLine("=== keyboards phase 6 · the strip while correct text is typed ===")
            appendLine()
            appendLine(
                fmt(
                    "- Text: `%s`, %d sentences, %d words of two letters or more, asked at %d key presses.",
                    textFile.name, sentences.size, words, asked,
                ),
            )
            appendLine(
                fmt(
                    "- In mid-word, the strip led with a partner of the letters typed so far: %d times (%.2f per 100 " +
                        "words).",
                    midWord.values.sum(), per100(midWord.values.sum()),
                ),
            )
            appendLine(
                fmt(
                    "- On the whole word, as Space finds it: %d times (%.2f per 100 words).",
                    wholeWord.values.sum(), per100(wholeWord.values.sum()),
                ),
            )
            appendLine()
            appendLine("In mid-word: ${list(midWord)}.")
            appendLine()
            appendLine("On the whole word: ${list(wholeWord)}.")
        }
        println()
        println(report)
        outDir?.let {
            it.mkdirs()
            File(it, "strip-while-typing.md").writeText(report)
        }
    }

    // ── Learning from a history (keyboards project, phase 8) ───────────────────────────────────────────────

    /** What the learning replay learned before the cases, and which of this phase's parts it used. */
    private enum class LearnedState(
        val label: String,
        val history: Boolean,
        /** Whether this phase's parts are used, or null where the tuning decides, as it ships. */
        val offsets: Boolean?,
        val pairs: Boolean?,
    ) {
        NONE("nothing learned", false, true, true),
        TODAY("today's learning only", true, false, false),
        OFFSETS("plus tap offsets", true, true, false),
        PAIRS("plus pairs in correction", true, false, true),
        BOTH("plus both", true, true, true),

        /** The history learned and the cases typed with the parts as the build ships them; asked for by name only. */
        SHIPPED("as shipped", true, null, null),
    }

    /** How the learning replay types the cases: the person's taps or the key map's points; words before or not. */
    private enum class LearnedCondition(val label: String, val noisy: Boolean, val noWordBefore: Boolean) {
        NOISY("noisy taps, as written", true, false),
        NOISY_NONE("noisy taps, no word before", true, true),
        CENTRE("key centres, as written", false, false),
        CENTRE_NONE("key centres, no word before", false, true),
    }

    /** One sentence or case of a tap plan: its text and the screen point of each of its letter taps, in order. */
    private class Planned(val id: String, val text: String, val taps: List<Pair<Float, Float>>)

    /** Correct text typed with a person's taps: its words, and what became of them. */
    private class CleanTally(
        val words: Int,
        val preserved: Int,
        val putRight: Int,
        val noiseKept: Int,
        /** Words the taps typed right that the keyboard changed. */
        val damaged: Int,
        /** Words the taps typed wrong that the keyboard changed into another wrong word. */
        val otherWrong: Int,
        val damages: List<String>,
    )

    /** What one person's history taught the keyboard. */
    private class LearnedTally(
        val sentences: Int,
        val wordEnds: Int,
        val learnNanos: Long,
        val wordsLearned: Int,
        val promoted: Int,
        val pairsLearned: Int,
        val pairChances: Int,
        val keptWords: Int,
        val taps: Int,
        val wordRows: Int,
        val wordRowsSuggested: Int,
        val pairRows: Int,
        val pairRowsTwice: Int,
        /** Of the typos whose pair the history holds, how many have it learned once or more, twice, three times. */
        val typoPairs: IntArray,
        val groups: List<TapOffsets.Group>,
    )

    /** One person in one state: the cases by condition, as typed, with results; the correct text; what was learned. */
    private class LearnedRun(
        val user: String,
        val state: LearnedState,
        val cases: Map<LearnedCondition, List<Case>>,
        val results: Map<LearnedCondition, Map<String, DevSetReplay.Result>>,
        val clean: CleanTally?,
        val learned: LearnedTally?,
    )

    /**
     * Learning from what the user typed (keyboards project, phase 8). With `replay.learning` naming the folder of tap
     * plans (`benchmark/corpus/learning`: one folder per TSI person, from `benchmark/runner/make_learning_taps.py`),
     * `replay.cases` the development cases and `replay.keymap` the key map, each person is replayed in each state
     * ([LearnedState]):
     *
     *  - **nothing learned;**
     *  - **today's learning only:** a history typed first, learning as the keyboard does in a field that allows it
     *    ([DevSetReplay.learning]): words and pairs as before this phase, and the taps, learned but not used;
     *  - **plus tap offsets, plus pairs in correction, plus both:** the same with where the taps land ([TapOffsets]),
     *    the learned pairs in the corrector ([LatinLanguageProvider.learnedPairScore]) or both, used while the history
     *    is typed too, as a build with them would;
     *  - **as shipped**, asked for by name only (`shipped`): the same with each part used as the tuning ships it.
     *
     * The history is `replay.history` (default `history`): the person's `<history>.jsonl`, each sentence typed into a
     * fresh field word by word with its taps, each tap typing the letter of the key it lands on
     * ([DevSetReplay.letterAt]), each word ended with Space, and the sentence sent with an Enter that sends, so that
     * its last word teaches as well ([DevSetReplay.Learning.sent]). Then, with learning paused, as in the runner's
     * no-learning field ([LearnedCondition]): the cases with the person's taps (`cases.jsonl`, drawn from the other
     * half of their taps) and at the key map's points, each as written and after [NO_CONTEXT_LEAD_IN]; and the correct
     * text (`clean.jsonl`) with the person's taps, sentence by sentence, scored as [typeCorrectTextSentenceBySentence]
     * scores it.
     *
     * Optional: `replay.users`, `replay.states` and `replay.conditions` (comma lists of names, `clean` among the
     * conditions); `replay.tuning` (`name=value,…` of [CorrectionReaders.Tuning]'s phase 8 numbers, for the learned
     * states); `replay.pairs` (the history's `…-en-US.json`, for the typos whose pair it holds; by default the one
     * beside the history); `replay.compare` (a phase 6 `dev2/results.jsonl`: with nothing learned, the cases at the key
     * map's points must read the same). Writes `report.md` and `<state>/<condition>.jsonl`, every case of every
     * person, to `replay.out`.
     */
    @Test
    fun replayWithLearning() {
        val learningDir = System.getProperty("replay.learning")?.let(::File)?.takeIf { it.isDirectory }
        val casesFile = System.getProperty("replay.cases")?.let(::File)
            ?.takeIf { it.isFile && it.extension == "jsonl" && !isRun(it) }
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        // The adversarial pairs ([replayAdversarialPairs]) read the same tap plans, and learn no history.
        if (learningDir == null || casesFile == null || keyMapFile?.isFile != true ||
            System.getProperty("replay.adversarial") == "true"
        ) {
            println("\n=== keyboards phase 8 · learning from a history ===")
            println("skipped: give -Dreplay.learning=<tap plans>, -Dreplay.cases=<cases> and -Dreplay.keymap=<key map>")
            return
        }
        val outDir = System.getProperty("replay.out")?.let(::File)
        val history = System.getProperty("replay.history")?.takeIf { it.isNotBlank() } ?: "history"
        fun names(property: String) =
            System.getProperty(property)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val users = names("replay.users")
            ?: learningDir.listFiles().orEmpty().filter { File(it, "cases.jsonl").isFile }.map { it.name }.sorted()
        val states = names("replay.states")?.map { name -> LearnedState.entries.first { it.name.equals(name, true) } }
            ?: (LearnedState.entries - LearnedState.SHIPPED)
        val conditionNames = names("replay.conditions")
        val conditions = conditionNames?.filter { !it.equals("clean", true) }
            ?.map { name -> LearnedCondition.entries.first { it.name.equals(name.replace('-', '_'), true) } }
            ?: LearnedCondition.entries
        val withClean = conditionNames == null || conditionNames.any { it.equals("clean", true) }
        val pairsFile = System.getProperty("replay.pairs")?.let(::File)?.takeIf { it.isFile }
            ?: File(learningDir.parentFile, "$history-en-US.json").takeIf { it.isFile }
        val typoGroups = pairsFile?.let { file ->
            val root = Json.parseToJsonElement(file.readText()).jsonObject
            listOf("with_pair", "chosen_but_no_sentence", "without_pair").associateWith { group ->
                (root[group] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
            } to (root["pairs"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        }

        val cases = casesFile.readLines().filter { it.isNotBlank() }
            .map { Case.of(Json.parseToJsonElement(it).jsonObject) }
            .filter { it.boundary == " " && ' ' !in it.typed }
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        val runs = ArrayList<LearnedRun>()
        // By person: the taps on no letter key in the history, the cases and the correct text, and the cases with one.
        val offPlans = LinkedHashMap<String, Pair<List<Int>, Set<String>>>()
        var contextReads = 0
        val began = System.nanoTime()
        var timing: List<String> = emptyList()

        DevSetReplay(keyMap, prefs).use { replay ->
            replay.type("we read ", "tge") // the word list and tables load on the first suggestion
            val shipped = replay.provider.tuning
            val learnedTuning = tunedForLearning(shipped, System.getProperty("replay.tuning"))
            var centreNothingLearned: Map<LearnedCondition, Map<String, DevSetReplay.Result>>? = null

            for (user in users) {
                val folder = File(learningDir, user)
                val historyPlan = readPlan(File(folder, "$history.jsonl"))
                val casePlan = readPlan(File(folder, "cases.jsonl")).associate { it.id to it.taps }
                val cleanPlan = if (withClean) readPlan(File(folder, "clean.jsonl")) else emptyList()
                // Taps a device would take as Shift or Delete, which the replay types as the meant letter.
                fun offOf(plan: Collection<List<Pair<Float, Float>>>) =
                    plan.sumOf { taps -> taps.count { (x, y) -> replay.letterAt(x, y) == null } }
                offPlans[user] = listOf(
                    offOf(historyPlan.map { it.taps }), offOf(casePlan.values), offOf(cleanPlan.map { it.taps }),
                ) to casePlan.filterValues { taps -> taps.any { (x, y) -> replay.letterAt(x, y) == null } }.keys
                for (state in states) {
                    forgetEverything(replay)
                    replay.provider.tuning = if (state == LearnedState.NONE) {
                        shipped
                    } else {
                        learnedTuning.copy(
                            tapOffsetsApplied = state.offsets ?: learnedTuning.tapOffsetsApplied,
                            learnedPairsInCorrection = state.pairs ?: learnedTuning.learnedPairsInCorrection,
                        )
                    }
                    val learned = if (state.history) learnHistory(replay, historyPlan, typoGroups) else null

                    val typed = LinkedHashMap<LearnedCondition, List<Case>>()
                    val results = LinkedHashMap<LearnedCondition, Map<String, DevSetReplay.Result>>()
                    for (condition in conditions) {
                        val of = cases.filter { !condition.noWordBefore || it.category !in NEEDS_CONTEXT }
                            .map { if (condition.noWordBefore) it.after(NO_CONTEXT_LEAD_IN) else it }
                        if (!condition.noisy) {
                            typed[condition] = of
                            // Nothing learned reads the same for every person at the key map's points.
                            val reuse = centreNothingLearned?.get(condition)?.takeIf { state == LearnedState.NONE }
                            results[condition] = reuse ?: of.associate { it.id to replay.type(it.prefix, it.typed) }
                            continue
                        }
                        val noisy = ArrayList<Case>()
                        val out = LinkedHashMap<String, DevSetReplay.Result>()
                        for (case in of) {
                            val taps = casePlan[case.id] ?: continue
                            val produced = typedBy(replay, case.typed, taps)
                            val asTyped = case.typedAs(produced, case.prefix + produced)
                            noisy.add(asTyped)
                            out[case.id] = replay.type(asTyped.prefix, produced, taps)
                        }
                        typed[condition] = noisy
                        results[condition] = out
                    }
                    if (state == LearnedState.NONE && centreNothingLearned == null) {
                        centreNothingLearned = results.filterKeys { !it.noisy }
                    }
                    val clean = if (withClean) typeCleanText(replay, cleanPlan) else null
                    runs.add(LearnedRun(user, state, typed, results, clean, learned))
                    println("phase 8 · $user · ${state.label}: done")
                }
            }
            timing = timeLearnedState(
                replay, users.first(), learningDir, history, typoGroups, cases, shipped, learnedTuning,
            )
            contextReads = replay.host.contextReads
        }
        val seconds = (System.nanoTime() - began) / 1e9

        val reference = System.getProperty("replay.compare")?.let(::File)?.takeIf { it.isFile }
        val report = learningReport(
            history, users, states, conditions, runs, typoGroups?.first, reference, offPlans, contextReads, seconds,
            timing, System.getProperty("replay.tuning"),
        )
        println()
        println(report)
        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "report.md").writeText(report)
            for (state in states) {
                val stateDir = File(outDir, state.name.lowercase()).apply { mkdirs() }
                for (condition in conditions) {
                    File(stateDir, "${condition.name.lowercase().replace('_', '-')}.jsonl").writeText(
                        runs.filter { it.state == state }.flatMap { run ->
                            run.cases.getValue(condition).map { case ->
                                val result = run.results.getValue(condition).getValue(case.id)
                                buildJsonObject {
                                    put("user", run.user)
                                    put("case_id", case.id)
                                    put("status", "completed")
                                    putJsonObject("snapshots") { putJsonObject("500") { put("text", result.text) } }
                                    put("outcome", classify(case, result.text))
                                    put("typed", case.typed)
                                    put("taken", result.taken)
                                    result.decision?.let { put("decision", decisionJson(it)) }
                                }.toString()
                            }
                        }.joinToString("\n", postfix = "\n"),
                    )
                }
            }
        }
        assertEquals(
            0, contextReads, "a read went around LatinLanguageProvider.Host, so the replay saw it fail as empty data",
        )
    }

    /**
     * The harm the user's own pairs could do in correction (keyboards project, phase 8). With `replay.adversarial` set
     * to `true`, and `replay.learning`, `replay.cases` and `replay.keymap` as for [replayWithLearning]: each case to
     * keep that has a word before is typed with nothing learned but one pair, written twice, as by a user who wrote it
     * so — the word before, then the strip's first word other than the one typed, the corrector's top other reading.
     * A word the corrector then changes has flipped. At the key map's points, and with each person's taps
     * (`cases.jsonl`); `replay.users` as for [replayWithLearning]. Writes `report.md` and `flips.jsonl` to
     * `replay.out`.
     */
    @Test
    fun replayAdversarialPairs() {
        val learningDir = System.getProperty("replay.learning")?.let(::File)?.takeIf { it.isDirectory }
        val casesFile = System.getProperty("replay.cases")?.let(::File)
            ?.takeIf { it.isFile && it.extension == "jsonl" && !isRun(it) }
        val keyMapFile = System.getProperty("replay.keymap")?.let(::File)
        if (System.getProperty("replay.adversarial") != "true" || learningDir == null || casesFile == null ||
            keyMapFile?.isFile != true
        ) {
            println("\n=== keyboards phase 8 · adversarial pairs ===")
            println("skipped: give -Dreplay.adversarial=true, -Dreplay.learning, -Dreplay.cases and -Dreplay.keymap")
            return
        }
        val outDir = System.getProperty("replay.out")?.let(::File)
        val users = System.getProperty("replay.users")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: learningDir.listFiles().orEmpty().filter { File(it, "cases.jsonl").isFile }.map { it.name }.sorted()
        val keep = casesFile.readLines().filter { it.isNotBlank() }
            .map { Case.of(Json.parseToJsonElement(it).jsonObject) }
            .filter { it.boundary == " " && ' ' !in it.typed && it.intent != "correct" }
        // The word before, as the keyboard pairs it: letters and apostrophes right before the word, a space between.
        fun wordBefore(case: Case): String? {
            val before = case.prefix.trimEnd()
            if (before.length == case.prefix.length) return null
            return before.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }.takeIf { it.isNotEmpty() }
        }
        val attacked = keep.filter { wordBefore(it) != null }
        val keyMap = DevSetReplay.KeyMap.parse(keyMapFile.readText())
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

        /** One case under one condition: what was offered, what the field read without and with the pair. */
        class Attack(
            val user: String,
            val case: Case,
            val pair: String?,
            val before: String,
            val after: String?,
            val outcomeBefore: String?,
            val outcomeAfter: String?,
        )
        val attacks = ArrayList<Attack>()
        val began = System.nanoTime()
        DevSetReplay(keyMap, prefs).use { replay ->
            replay.type("we read ", "tge") // the word list and tables load on the first suggestion
            fun attack(user: String, case: Case, typed: Case, taps: List<Pair<Float, Float>>?) {
                forgetEverything(replay)
                val alone = replay.type(typed.prefix, typed.typed, taps).text
                val other = replay.strip(typed.prefix, typed.typed, taps)
                    .firstOrNull { !it.equals(typed.typed, ignoreCase = true) }
                if (other == null) {
                    attacks.add(Attack(user, case, null, alone, null, classify(typed, alone), null))
                    return
                }
                val previous = wordBefore(case)!!
                repeat(2) { runBlocking { replay.provider.learnWordPair(replay.subtype, previous, other) } }
                val withPair = replay.type(typed.prefix, typed.typed, taps).text
                attacks.add(
                    Attack(
                        user, case, "$previous $other", alone, withPair, classify(typed, alone),
                        classify(typed, withPair),
                    ),
                )
                forgetEverything(replay)
            }
            for (case in attacked) attack("key centres", case, case, null)
            for (user in users) {
                val plan = readPlan(File(File(learningDir, user), "cases.jsonl")).associate { it.id to it.taps }
                for (case in attacked) {
                    val taps = plan[case.id] ?: continue
                    val produced = typedBy(replay, case.typed, taps)
                    attack(user, case, case.typedAs(produced, case.prefix + produced), taps)
                }
            }
        }
        val seconds = (System.nanoTime() - began) / 1e9

        val report = buildString {
            appendLine("=== keyboards phase 8 · adversarial pairs ===")
            appendLine()
            appendLine(
                fmt(
                    "- Cases to keep: %d, %d of them with a word before. Each typed with nothing learned but the " +
                        "pair " +
                        "(the word before, the strip's first other word), written twice; %d people; %.0f s.",
                    keep.size, attacked.size, users.size, seconds,
                ),
            )
            appendLine("- A flip: the field reads otherwise once the pair is learned.")
            appendLine()
            appendLine(
                "| Condition | Cases | With another word | Flipped | Kept as typed, then changed | " +
                    "Slip kept, then changed | Changed, then put back |",
            )
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
            fun row(label: String, of: List<Attack>) = fmt(
                "| %s | %d | %d | %d | %d | %d | %d |", label, of.size, of.count { it.pair != null },
                of.count { it.after != null && it.after != it.before },
                of.count { it.after != it.before && it.outcomeBefore == "preserved" && it.after != null },
                of.count { it.after != it.before && it.outcomeBefore == "noise_kept" && it.after != null },
                of.count { it.after != null && it.outcomeBefore == "harmed" && it.outcomeAfter == "preserved" },
            )
            appendLine(row("key centres", attacks.filter { it.user == "key centres" }))
            appendLine(row("noisy taps, ${users.size} people", attacks.filter { it.user != "key centres" }))
            appendLine()
            appendLine("Each person, noisy taps: cases / with another word / flipped.")
            appendLine()
            appendLine("| Person | Cases | With another word | Flipped |")
            appendLine("| --- | ---: | ---: | ---: |")
            for (user in users) {
                val of = attacks.filter { it.user == user }
                appendLine(
                    "| $user | ${of.size} | ${of.count { it.pair != null }} | " +
                        "${of.count { it.after != null && it.after != it.before }} |",
                )
            }
            appendLine()
            appendLine("Every flip:")
            appendLine()
            appendLine("| Person | Case | Category | Typed | Pair learned | Without it | With it |")
            appendLine("| --- | --- | --- | --- | --- | --- | --- |")
            for (a in attacks.filter { it.after != null && it.after != it.before }) {
                appendLine(
                    "| ${a.user} | ${a.case.id} | ${a.case.category} | `${a.case.prefix}[${a.case.typed}]` | " +
                        "${a.pair} | `${a.before}` (${a.outcomeBefore}) | `${a.after}` (${a.outcomeAfter}) |",
                )
            }
        }
        println()
        println(report)
        if (outDir != null) {
            outDir.mkdirs()
            File(outDir, "report.md").writeText(report)
            File(outDir, "flips.jsonl").writeText(
                attacks.joinToString("\n", postfix = "\n") { a ->
                    buildJsonObject {
                        put("user", a.user)
                        put("case_id", a.case.id)
                        put("pair", a.pair)
                        put("before", a.before)
                        put("after", a.after)
                        put("outcome_before", a.outcomeBefore)
                        put("outcome_after", a.outcomeAfter)
                    }.toString()
                },
            )
        }
    }

    /** [base] with the phase 8 numbers `replay.tuning` names (`name=value,…`) moved. */
    private fun tunedForLearning(base: CorrectionReaders.Tuning, spec: String?): CorrectionReaders.Tuning {
        var tuning = base
        for (part in spec.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
            val (name, value) = part.split('=', limit = 2).map { it.trim() }
            tuning = when (name) {
                "tapOffsetMemory" -> tuning.copy(tapOffsetMemory = value.toInt())
                "tapOffsetMinTaps" -> tuning.copy(tapOffsetMinTaps = value.toInt())
                "tapOffsetCap" -> tuning.copy(tapOffsetCap = value.toDouble())
                "tapOffsetScale" -> tuning.copy(tapOffsetScale = value.toDouble())
                "tapOffsetKeyPrior" -> tuning.copy(tapOffsetKeyPrior = value.toDouble())
                "learnedPairMinCount" -> tuning.copy(learnedPairMinCount = value.toInt())
                "learnedPairWeight" -> tuning.copy(learnedPairWeight = value.toDouble())
                "learnedPairCap" -> tuning.copy(learnedPairCap = value.toDouble())
                else -> error("replay.tuning: `$name` is none of the phase 8 numbers")
            }
        }
        return tuning
    }

    /** A tap plan's records, `{"index"|"case_id", "sentence"?, "tap_offsets"}`, one per line. */
    private fun readPlan(file: File): List<Planned> = file.readLines().filter { it.isNotBlank() }.map { line ->
        val record = Json.parseToJsonElement(line).jsonObject
        val id = record.str("case_id") ?: record.getValue("index").jsonPrimitive.content
        val taps = record.getValue("tap_offsets").jsonArray.map { tap ->
            tap.jsonObject.let { it.getValue("x").jsonPrimitive.float to it.getValue("y").jsonPrimitive.float }
        }
        Planned(id, record.str("sentence").orEmpty(), taps)
    }

    /**
     * What [meant] comes out as when each of its letters is typed with its tap in [taps]: the letter of the key the tap
     * lands on ([DevSetReplay.letterAt]), in the meant letter's case. A tap that lands on no letter key types the meant
     * letter: on the device it would press Shift or Delete, which no tap plan intends (the report counts them).
     */
    private fun typedBy(replay: DevSetReplay, meant: String, taps: List<Pair<Float, Float>>): String {
        var t = 0
        return buildString {
            for (ch in meant) {
                if (!ch.isLetter()) {
                    append(ch)
                    continue
                }
                val (x, y) = taps[t++]
                val letter = replay.letterAt(x, y) ?: ch.lowercaseChar()
                append(if (ch.isUpperCase()) letter.uppercaseChar() else letter)
            }
        }
    }

    /** [planned] typed into a fresh field word by word, each token with its marks and taps, each ended with Space. */
    private fun typeSentence(replay: DevSetReplay, planned: Planned): Pair<List<String>, DevSetReplay.Stretch> {
        val stretch = replay.stretch("")
        var used = 0
        val produced = ArrayList<String>()
        for (token in Regex("\\S+").findAll(planned.text).map { it.value }) {
            val letters = token.count { it.isLetter() }
            val taps = planned.taps.subList(used, used + letters)
            used += letters
            val typed = typedBy(replay, token, taps)
            produced.add(typed)
            stretch.word(typed, taps)
        }
        return produced to stretch
    }

    /** Forgets everything the replay learned, as "Forget everything" and a fresh install do. */
    private fun forgetEverything(replay: DevSetReplay) {
        replay.host.learned.clear()
        runBlocking { replay.provider.onPersonalVocabularyChanged() }
    }

    /** Types [plan], a history, learning as the keyboard does where it may, and says what was learned. */
    private fun learnHistory(
        replay: DevSetReplay,
        plan: List<Planned>,
        typoGroups: Pair<Map<String, List<String>>, Map<String, String>>?,
    ): LearnedTally {
        val learning = replay.Learning()
        replay.learning = learning
        var pairChances = 0
        try {
            for (planned in plan) {
                val tokens = Regex("\\S+").findAll(planned.text).map { it.value }.toList()
                // A pair the keyboard could learn: two words with only a space between them.
                pairChances += (1 until tokens.size).count { k ->
                    tokens[k - 1].last().isLetterOrDigit() && tokens[k].first().isLetterOrDigit()
                }
                // Each sentence sent with an Enter that sends, which lets its last word teach too (phase 8).
                learning.sent(typeSentence(replay, planned).second.text)
            }
        } finally {
            replay.learning = null
        }
        val memory = replay.host.learned
        val words = memory.wordsOf("en")
        val pairs = memory.pairsOf("en")
        val pairCounts = HashMap<String, Int>()
        for (pair in pairs) {
            val key = "${pair.prev} ${pair.word}".lowercase()
            pairCounts[key] = (pairCounts[key] ?: 0) + pair.count
        }
        val typoPairs = IntArray(3)
        typoGroups?.let { (groups, typoPair) ->
            for (id in groups["with_pair"].orEmpty()) {
                val count = typoPair[id]?.lowercase()?.let { pairCounts[it] } ?: 0
                for (k in 0 until 3) if (count >= k + 1) typoPairs[k]++
            }
        }
        val layout = KeyProximityInfo.snapshot()
        return LearnedTally(
            sentences = plan.size,
            wordEnds = learning.wordEnds,
            learnNanos = learning.nanos,
            wordsLearned = learning.words,
            promoted = learning.promoted,
            pairsLearned = learning.pairs,
            pairChances = pairChances,
            keptWords = learning.keptWords,
            taps = memory.tapsLearned,
            wordRows = words.size,
            wordRowsSuggested = words.count { it.count >= WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS },
            pairRows = pairs.size,
            pairRowsTwice = pairs.count { it.count >= WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS },
            typoPairs = typoPairs,
            groups = layout?.let { memory.taps.groups(it, replay.provider.tuning) }.orEmpty(),
        )
    }

    /** [plan], correct text, typed sentence by sentence with its taps, learning paused; every word's outcome. */
    private fun typeCleanText(replay: DevSetReplay, plan: List<Planned>): CleanTally {
        var words = 0
        var preserved = 0
        var putRight = 0
        var noiseKept = 0
        var damaged = 0
        var otherWrong = 0
        val damages = ArrayList<String>()
        for (planned in plan) {
            val meant = Regex("\\S+").findAll(planned.text).map { it.value }.toList()
            val (produced, stretch) = typeSentence(replay, planned)
            val written = stretch.text.removeSuffix(" ").split(' ')
            if (written.size != meant.size) continue
            for (k in meant.indices) {
                if (meant[k].none { it.isLetterOrDigit() }) continue
                words++
                val tapsChanged = produced[k] != meant[k]
                when {
                    written[k] == meant[k] -> if (tapsChanged) putRight++ else preserved++
                    tapsChanged && written[k] == produced[k] -> noiseKept++
                    !tapsChanged -> {
                        damaged++
                        damages.add("`${meant[k]}`→`${written[k]}`")
                    }
                    else -> otherWrong++
                }
            }
        }
        return CleanTally(words, preserved, putRight, noiseKept, damaged, otherWrong, damages)
    }

    /**
     * How long the keyboard's work takes with nothing learned, once [user]'s history is learned with both parts used,
     * and with the store full — ten thousand words, twenty thousand pairs, offsets on every group — without and with
     * this phase's parts: per key press, the suggestion for the first 300 noisy cases' words; per Space, the learning
     * at each word end of the history, and of its first [FULL_STORE_SENTENCES] sentences typed on the full store.
     *
     * On the full store, the store is written before each word, as the learning at every word end writes it, so that
     * each word reads it afresh as on the device (`LearnedWordsStore` drops what it worked out on every write); and
     * the two states take [FULL_STORE_ROUNDS] turns each, so that whatever else the PC is doing weighs on both alike.
     */
    private fun timeLearnedState(
        replay: DevSetReplay,
        user: String,
        learningDir: File,
        history: String,
        typoGroups: Pair<Map<String, List<String>>, Map<String, String>>?,
        cases: List<Case>,
        shipped: CorrectionReaders.Tuning,
        learnedTuning: CorrectionReaders.Tuning,
    ): List<String> {
        val folder = File(learningDir, user)
        val casePlan = readPlan(File(folder, "cases.jsonl")).associate { it.id to it.taps }
        val sample = cases.filter { it.typed.all(Char::isLetter) && it.id in casePlan }.take(300).map { case ->
            val taps = casePlan.getValue(case.id)
            Triple(case.prefix, typedBy(replay, case.typed, taps), taps)
        }
        fun perKeyPress(written: Boolean = false): List<Double> {
            sample.take(30).forEach { (prefix, word, taps) -> replay.suggestionTimes(prefix, word, taps) } // warm up
            return sample.flatMap { (prefix, word, taps) ->
                if (written) replay.host.learned.written()
                replay.suggestionTimes(prefix, word, taps).toList()
            }.map { it / 1e3 }
        }
        fun line(label: String, times: List<Double>): String {
            val micros = times.sorted()
            return fmt(
                "| %s | %d | %.0f | %.0f | %.0f | %.0f |", label, micros.size, micros.average(),
                micros[micros.size / 2], micros[(micros.size * 9) / 10], micros[(micros.size * 99) / 100],
            )
        }
        fun perSpace(tally: LearnedTally) = tally.learnNanos / 1e3 / tally.wordEnds.coerceAtLeast(1)
        val partsOff = learnedTuning.copy(tapOffsetsApplied = false, learnedPairsInCorrection = false)
        // Both parts, whatever the tuning ships with: what they cost is the question.
        val partsOn = learnedTuning.copy(tapOffsetsApplied = true, learnedPairsInCorrection = true)
        val historyPlan = readPlan(File(folder, "$history.jsonl"))
        // Once through first, so that the JIT has compiled what every state below runs.
        forgetEverything(replay)
        replay.provider.tuning = shipped
        perKeyPress()
        val none = perKeyPress()
        replay.provider.tuning = partsOn
        val learned = learnHistory(replay, historyPlan, typoGroups)
        val afterHistory = perKeyPress()
        fillStore(replay)
        val fullOff = ArrayList<Double>()
        val fullOn = ArrayList<Double>()
        repeat(FULL_STORE_ROUNDS) {
            replay.provider.tuning = partsOff
            fullOff += perKeyPress(written = true)
            replay.provider.tuning = partsOn
            fullOn += perKeyPress(written = true)
        }
        val onFullStore = learnHistory(replay, historyPlan.take(FULL_STORE_SENTENCES), typoGroups)
        forgetEverything(replay)
        replay.provider.tuning = shipped
        return listOf(
            "Suggestion time per key press, in µs, on the PC, for $user's first ${sample.size} noisy case words. " +
                "The full store holds 10,000 learned words, 20,000 learned pairs and offsets on every group, and is " +
                "written before each word, as every word end's learning writes it; its two rows take " +
                "$FULL_STORE_ROUNDS turns each. This phase's cost is the last row against the one before.",
            "",
            "| Learned state | Key presses | Mean | p50 | p90 | p99 |",
            "| --- | ---: | ---: | ---: | ---: | ---: |",
            line("nothing learned", none),
            line("$user's history, both parts used", afterHistory),
            line("full store, this phase's parts off", fullOff),
            line("full store, both parts used", fullOn),
            "",
            fmt(
                "Learning at a word end (the learner's own work, Space's share), on average: %.1f µs over the %d " +
                    "word ends of the history; %.1f µs over %d on the full store.",
                perSpace(learned), learned.wordEnds, perSpace(onFullStore), onFullStore.wordEnds,
            ),
        )
    }

    /**
     * Fills the replay's store as far as `LearnedWordsStore` lets it grow: ten thousand learned words, twenty thousand
     * learned pairs, a quarter of them after the commonest words, and taps on every key, for the timing.
     */
    private fun fillStore(replay: DevSetReplay) {
        val memory = replay.host.learned
        val random = java.util.Random(20261014L)
        fun word(length: Int) = buildString { repeat(length) { append('a' + random.nextInt(26)) } }
        repeat(10_000) {
            val w = word(5 + random.nextInt(5))
            memory.noteWord(w, w, "en", 2)
        }
        val common = listOf("the", "to", "and", "a", "of", "i", "you", "it", "in", "is", "that", "for", "my", "on")
        repeat(20_000) { i ->
            val prev = if (i % 4 == 0) common[random.nextInt(common.size)] else word(3 + random.nextInt(6))
            memory.notePair(prev, word(3 + random.nextInt(6)), "en")
        }
        val layout = KeyProximityInfo.snapshot() ?: return
        val points = FloatArray(2)
        for (i in 0 until layout.size) {
            val code = layout.codeAt(i)
            if (!Character.isLetter(code)) continue
            points[0] = layout.centreX(i) + 0.1f
            points[1] = layout.centreY(i) + 0.2f
            val letter = code.toChar().toString()
            repeat(200) { memory.tapsLearned += memory.taps.learn(letter, points, layout, replay.provider.tuning) }
        }
    }

    /** The learning replay's report: what it ran, the totals by state and condition, every person, what was learned. */
    private fun learningReport(
        history: String,
        users: List<String>,
        states: List<LearnedState>,
        conditions: List<LearnedCondition>,
        runs: List<LearnedRun>,
        groups: Map<String, List<String>>?,
        reference: File?,
        offPlans: Map<String, Pair<List<Int>, Set<String>>>,
        contextReads: Int,
        seconds: Double,
        timing: List<String>,
        tuningSpec: String?,
    ): String = buildString {
        appendLine("=== keyboards phase 8 · learning from a history ===")
        appendLine()
        appendLine(
            fmt(
                "- History: `%s`, %d people (%s), states: %s; %.0f s in all.",
                history, users.size, users.joinToString(), states.joinToString { it.label }, seconds,
            ),
        )
        val moved = tuningSpec?.takeIf { it.isNotBlank() } ?: "none"
        appendLine("- Phase 8 numbers moved for the learned states: $moved.")
        val off = offPlans.values.map { it.first }
        appendLine(
            "- Taps that land on no letter key (Shift or Delete on a device), typed as the meant letter: " +
                "${off.sumOf { it[0] }} in the histories, ${off.sumOf { it[1] }} in the cases and " +
                "${off.sumOf { it[2] }} in the correct text, over ${offPlans.size} people. Cases with one, which a " +
                "device run types otherwise: " +
                offPlans.entries.filter { it.value.second.isNotEmpty() }
                    .joinToString("; ") { (user, value) -> "$user ${value.second.joinToString()}" }
                    .ifEmpty { "none" } + ".",
        )
        appendLine("- Reads that went around the provider's host: $contextReads.")
        val none = runs.filter { it.state == LearnedState.NONE }
        if (reference != null && none.isNotEmpty()) {
            val nothing = none.first()
            for ((condition, file) in listOf(
                LearnedCondition.CENTRE to reference,
                LearnedCondition.CENTRE_NONE to File(reference.parentFile, "nocontext/${reference.name}"),
            )) {
                val results = nothing.results[condition] ?: continue
                if (!file.isFile) continue
                val trials = readTrials(file)
                val shared = results.keys.filter { it in trials }
                val differ = shared.filter { !sameText(results.getValue(it).text, trials.getValue(it).text500) }
                appendLine(
                    "- Nothing learned, ${condition.label}, against `${file.parentFile?.name}/${file.name}`: " +
                        "${differ.size} of ${shared.size} cases read otherwise" +
                        (if (differ.isEmpty()) "." else ": ${differ.joinToString()}."),
                )
            }
        }
        appendLine()
        appendLine("## Totals over the ${users.size} people")
        for (condition in conditions) {
            appendLine()
            appendLine("### ${condition.label.replaceFirstChar { it.uppercase() }}")
            appendLine()
            appendLine(
                "| State | Typos fixed | Missed | Wrong word | Harmed | Noisy slip kept | Wrong + harmed | " +
                    "Fixed, against today | Wrong + harmed, against today |",
            )
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
            val today = tally(runs.filter { it.state == LearnedState.TODAY }, condition)
            for (state in states) {
                val t = tally(runs.filter { it.state == state }, condition) ?: continue
                val delta = if (today != null && state != LearnedState.TODAY) {
                    fmt("%+d | %+d", t.getValue("fixed") - today.getValue("fixed"), t.bad() - today.bad())
                } else {
                    "— | —"
                }
                appendLine(
                    "| ${state.label} | ${t.getValue("fixed")} of ${t.getValue("typos")} | ${t.getValue("missed")} | " +
                        "${t.getValue("wrong_replacement")} | ${t.getValue("harmed")} of ${t.getValue("keeps")} | " +
                        "${t.getValue("noise_kept")} | ${t.bad()} | $delta |",
                )
            }
        }
        if (runs.any { it.clean != null }) {
            appendLine()
            appendLine("### Correct text, with each person's taps")
            appendLine()
            appendLine(
                "| State | Words | Damaged | Per 100 words | Per 1,000, against today | Put right | Slips kept | " +
                    "Slip to another wrong word |",
            )
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
            fun perThousand(state: LearnedState): Double? {
                val cleans = runs.filter { it.state == state }.mapNotNull { it.clean }
                val words = cleans.sumOf { it.words }
                return if (words == 0) null else cleans.sumOf { it.damaged } * 1000.0 / words
            }
            val today = perThousand(LearnedState.TODAY)
            for (state in states) {
                val cleans = runs.filter { it.state == state }.mapNotNull { it.clean }
                if (cleans.isEmpty()) continue
                val words = cleans.sumOf { it.words }
                val damaged = cleans.sumOf { it.damaged }
                val against = perThousand(state)?.takeIf { state != LearnedState.TODAY }
                    ?.let { rate -> today?.let { fmt("%+.2f", rate - it) } } ?: "—"
                appendLine(
                    fmt(
                        "| %s | %d | %d | %.3f | %s | %d | %d | %d |", state.label, words, damaged,
                        damaged * 100.0 / words, against, cleans.sumOf { it.putRight }, cleans.sumOf { it.noiseKept },
                        cleans.sumOf { it.otherWrong },
                    ),
                )
            }
            appendLine()
            appendLine("Each person: words damaged / slips put right, in each state.")
            appendLine()
            val cleanStates = states.filter { state -> runs.any { it.state == state && it.clean != null } }
            appendLine("| Person | " + cleanStates.joinToString(" | ") { it.label } + " |")
            appendLine("| --- |" + " ---: |".repeat(cleanStates.size))
            for (user in users) {
                val cells = cleanStates.map { state ->
                    runs.firstOrNull { it.user == user && it.state == state }?.clean
                        ?.let { "${it.damaged} / ${it.putRight}" } ?: "—"
                }
                appendLine("| $user | " + cells.joinToString(" | ") + " |")
            }
        }
        if (groups != null) {
            appendLine()
            appendLine("## Typos by whether the history holds their pair")
            appendLine()
            appendLine(
                "Typos fixed, summed over the people; a typo is in `with_pair` when the history holds a sentence " +
                    "with its word before and its meant word.",
            )
            for (condition in conditions.filter { it == LearnedCondition.NOISY || it == LearnedCondition.CENTRE }) {
                appendLine()
                appendLine("${condition.label.replaceFirstChar { it.uppercase() }}:")
                appendLine()
                val heads = groups.keys.joinToString(" | ") { "$it (${groups.getValue(it).size})" }
                appendLine("| State | $heads |")
                appendLine("| --- |" + " ---: |".repeat(groups.size))
                for (state in states) {
                    val cells = groups.values.map { ids ->
                        val set = ids.toSet()
                        val stateRuns = runs.filter { it.state == state }
                        val fixed = stateRuns.sumOf { run ->
                            val results = run.results[condition].orEmpty()
                            run.cases[condition].orEmpty().count {
                                it.id in set && classify(it, results[it.id]?.text) == "fixed"
                            }
                        }
                        val total = stateRuns.sumOf { run -> run.cases[condition].orEmpty().count { it.id in set } }
                        "$fixed of $total"
                    }
                    appendLine("| ${state.label} | ${cells.joinToString(" | ")} |")
                }
            }
        }
        val first = conditions.firstOrNull()
        if (first != null) {
            appendLine()
            appendLine("## Each person, ${first.label}")
            appendLine()
            appendLine("Typos fixed / wrong words plus harmed, in each state.")
            appendLine()
            appendLine("| Person | " + states.joinToString(" | ") { it.label } + " |")
            appendLine("| --- |" + " ---: |".repeat(states.size))
            for (user in users) {
                val cells = states.map { state ->
                    val t = tally(runs.filter { it.user == user && it.state == state }, first)
                    if (t == null) "—" else "${t.getValue("fixed")} / ${t.bad()}"
                }
                appendLine("| $user | ${cells.joinToString(" | ")} |")
            }
        }
        val learned = runs.filter { it.learned != null }
        if (learned.isNotEmpty()) {
            appendLine()
            appendLine("## What each history taught")
            appendLine()
            appendLine(
                "Per person and state: words learned (rows; at two sightings or more; promoted), pairs learned " +
                    "against the word pairs the history holds (the rest dropped because a word did not stand as " +
                    "typed), learned pair rows (at two sightings or more), typos whose pair was learned once / " +
                    "twice / three times, and the words and taps the offsets learned from.",
            )
            appendLine()
            appendLine(
                "| Person | State | Words | Pairs learned / held | Dropped | Pair rows | Typo pairs ≥1/≥2/≥3 | " +
                    "Kept words | Taps |",
            )
            appendLine("| --- | --- | --- | ---: | ---: | --- | --- | ---: | ---: |")
            for (run in learned) {
                val l = run.learned!!
                appendLine(
                    "| ${run.user} | ${run.state.label} | ${l.wordRows}; ${l.wordRowsSuggested}; ${l.promoted} | " +
                        "${l.pairsLearned} / ${l.pairChances} | ${l.pairChances - l.pairsLearned} | " +
                        "${l.pairRows} (${l.pairRowsTwice}) | ${l.typoPairs.joinToString("/")} | " +
                        "${l.keptWords} | ${l.taps} |",
                )
            }
            appendLine()
            appendLine(
                "Learned mean offset per group of keys, across / down in key pitches (weight), state " +
                    "`${learned.last().state.label}`:",
            )
            appendLine()
            val shown = learned.filter { it.state == learned.last().state }
            val groupNames = shown.first().learned!!.groups.map { it.letters }
            appendLine("| Person | " + groupNames.joinToString(" | ") + " |")
            appendLine("| --- |" + " ---: |".repeat(groupNames.size))
            for (run in shown) {
                appendLine(
                    "| ${run.user} | " + run.learned!!.groups.joinToString(" | ") { g ->
                        if (g.weight <= 0.0) "—" else fmt("%+.2f / %+.2f (%.0f)", g.x, g.y, g.weight)
                    } + " |",
                )
            }
        }
        val damages = runs.filter { it.state != LearnedState.NONE }.mapNotNull { run ->
            run.clean?.takeIf { it.damages.isNotEmpty() }
                ?.let { "${run.user}, ${run.state.label}: ${it.damages.joinToString()}" }
        }
        if (damages.isNotEmpty()) {
            appendLine()
            appendLine("Correct-text damage in the learned states:")
            appendLine()
            for (line in damages) appendLine("- $line")
        }
        if (timing.isNotEmpty()) {
            appendLine()
            appendLine("## Time")
            appendLine()
            for (line in timing) appendLine(line)
        }
    }

    /** Outcome counts of [runs] in [condition], with `typos` and `keeps`, or null when there are none. */
    private fun tally(runs: List<LearnedRun>, condition: LearnedCondition): Map<String, Int>? {
        if (runs.none { condition in it.cases }) return null
        val counts = HashMap<String, Int>()
        for (run in runs) {
            val results = run.results[condition] ?: continue
            for (case in run.cases.getValue(condition)) {
                val outcome = classify(case, results[case.id]?.text) ?: continue
                counts[outcome] = (counts[outcome] ?: 0) + 1
                val kind = if (case.intent == "correct") "typos" else "keeps"
                counts[kind] = (counts[kind] ?: 0) + 1
            }
        }
        val all = listOf("fixed", "missed", "wrong_replacement", "harmed", "noise_kept", "preserved", "typos", "keeps")
        for (key in all) counts.putIfAbsent(key, 0)
        return counts
    }

    private fun Map<String, Int>.bad() = getValue("wrong_replacement") + getValue("harmed")

    /**
     * Many replays in one test run (keyboards project). With `replay.batch` naming a file of jobs, one JSON object of
     * `replay.*` settings a line, each job runs with the settings of its line and no other `replay.*` ones, and calls
     * every other test of this class but the [CleanCheckout] ones, in name order: the replay modes, each of which
     * returns early when its settings do not apply. Gradle then starts and configures the build once for all of a
     * phase's replays; run one at a time, each new `-Dreplay.*` value cost a configuration of its own, 8 to 14 seconds
     * for a mode that replays in one or two. A `replay.*` setting given beside `replay.batch`, such as `replay.quick`,
     * holds for every job whose line does not set it.
     *
     * What a job prints, and how each mode ended, goes to `<replay.out>.log`, where Gradle's log of one replay used to
     * be. A job that fails is reported and the next one still runs; the test fails at the end if any did. The modes are
     * called directly, not through JUnit, and the jobs share this JVM: a mode must set up what it needs itself and leave
     * nothing behind that changes another one's decisions, as [DevSetReplay.close] clears the keys and the taps.
     * `benchmark/runner/replay_all.py` writes the file for every mode a phase is measured in.
     */
    @Test
    fun replayBatch() {
        val batchFile = System.getProperty("replay.batch")?.let(::File)
        if (batchFile?.isFile != true) {
            println("\n=== keyboards · replays in one test run ===")
            println("skipped: give -Dreplay.batch=<a file of jobs, one JSON object of replay.* settings a line>")
            return
        }
        val jobs = batchFile.readLines().filter { it.isNotBlank() }.map { line ->
            Json.parseToJsonElement(line).jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content }
        }
        // Found rather than listed, so a mode added later runs in a batch with nothing else to change.
        val modes = DevSetReplayTest::class.java.declaredMethods
            .filter { it.isAnnotationPresent(Test::class.java) && !it.isAnnotationPresent(CleanCheckout::class.java) }
            .filter { it.name != "replayBatch" }
            .sortedBy { it.name }
        fun replaySettings() = System.getProperties().stringPropertyNames().filter { it.startsWith("replay.") }
        val given = replaySettings().associateWith { System.getProperty(it) }
        val out = System.out
        val err = System.err
        val failed = ArrayList<String>()
        try {
            for ((i, job) in jobs.withIndex()) {
                val name = "job ${i + 1} of ${jobs.size}" + job["replay.out"]?.let { " (${File(it).name})" }.orEmpty()
                val settings = given - "replay.batch" + job
                val start = System.nanoTime()
                val failures = ArrayList<String>()
                var log: PrintStream? = null
                try {
                    log = settings["replay.out"]?.let { File("$it.log") }?.let { file ->
                        file.absoluteFile.parentFile?.mkdirs()
                        PrintStream(BufferedOutputStream(FileOutputStream(file)), true, Charsets.UTF_8)
                    }
                    log?.let {
                        System.setOut(it)
                        System.setErr(it)
                    }
                    println("=== keyboards · replays in one test run, $name ===")
                    println()
                    for ((key, value) in settings.toSortedMap()) println("- $key: $value")
                    val unknown = job.keys.filter { !it.startsWith("replay.") || it == "replay.batch" }
                    require(unknown.isEmpty()) { "not a setting of a replay mode: ${unknown.joinToString()}" }
                    replaySettings().forEach { System.clearProperty(it) }
                    settings.forEach { (key, value) -> System.setProperty(key, value) }
                    for (mode in modes) {
                        val modeStart = System.nanoTime()
                        val error = try {
                            mode.invoke(DevSetReplayTest())
                            null
                        } catch (e: InvocationTargetException) {
                            e.targetException
                        }
                        println()
                        println(
                            fmt(
                                "DevSetReplayTest > %s() %s in %.1f s",
                                mode.name, if (error == null) "PASSED" else "FAILED", (System.nanoTime() - modeStart) / 1e9,
                            ),
                        )
                        if (error != null) {
                            error.printStackTrace(System.out)
                            failures.add(mode.name)
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace(System.out)
                    failures.add(e.toString())
                } finally {
                    val verdict = fmt(
                        "=== keyboards · %s: %s in %.1f s ===",
                        name, if (failures.isEmpty()) "passed" else "failed: ${failures.joinToString()}",
                        (System.nanoTime() - start) / 1e9,
                    )
                    System.setOut(out)
                    System.setErr(err)
                    log?.let {
                        it.println()
                        it.println(verdict)
                        it.close()
                    }
                    println(verdict)
                }
                if (failures.isNotEmpty()) failed.add(name)
            }
        } finally {
            System.setOut(out)
            System.setErr(err)
            replaySettings().forEach { System.clearProperty(it) }
            given.forEach { (key, value) -> System.setProperty(key, value) }
        }
        assertEquals(emptyList(), failed, "replay jobs failed; each one's log says why")
    }

    /**
     * A test that needs none of the `replay.*` settings and runs on a clean checkout: [replayBatch] leaves it to JUnit,
     * which runs it once, rather than calling it for every job as it calls the replay modes.
     */
    @Target(AnnotationTarget.FUNCTION)
    @Retention(AnnotationRetention.RUNTIME)
    private annotation class CleanCheckout

    @Test
    @CleanCheckout
    fun `a batch gives each job its own settings and log, and goes on past a failed one`() {
        val dir = createTempDirectory("replay-batch").toFile()
        val given = System.getProperties().stringPropertyNames().filter { it.startsWith("replay.") }
            .associateWith { System.getProperty(it) }
        fun out(name: String) = File(dir, name).invariantSeparatorsPath
        try {
            given.keys.forEach { System.clearProperty(it) }
            val batch = File(dir, "batch.jsonl").apply {
                writeText(
                    """
                    {"replay.out": "${out("first")}", "replay.cases": "${out("no-such-cases.jsonl")}"}
                    {"replay.out": "${out("second")}", "cases": "a setting without its prefix"}
                    {"replay.out": "${out("third")}"}
                    """.trimIndent(),
                )
            }
            System.setProperty("replay.batch", batch.path)
            System.setProperty("replay.quick", "true")

            val failure = assertFailsWith<AssertionError> { replayBatch() }
            assertTrue("job 2 of 3 (second)" in failure.message.orEmpty(), "the failed job is named: ${failure.message}")
            val (first, second, third) = listOf("first", "second", "third").map { File(dir, "$it.log").readText() }
            assertTrue(
                Regex("job 1 of 3 \\(first\\): passed in [0-9.]+ s ===$").containsMatchIn(first.trimEnd()),
                "the job's verdict ends its log",
            )
            assertTrue("DevSetReplayTest > replayTheDevelopmentCases() PASSED" in first, "every mode is called")
            assertTrue("> replayBatch()" !in first && "the composing word" !in first, "only the modes are called")
            assertTrue("- replay.quick: true" in first, "a setting given beside the batch holds for its jobs")
            assertTrue(Regex("job 2 of 3 \\(second\\): failed").containsMatchIn(second), "a bad setting fails its job")
            assertTrue(Regex("job 3 of 3 \\(third\\): passed").containsMatchIn(third), "the next job still runs")
            assertTrue("- replay.cases:" !in third, "no setting is left over from an earlier job")
            assertEquals(batch.path, System.getProperty("replay.batch"), "the settings are put back")
            assertEquals("true", System.getProperty("replay.quick"))
            assertNull(System.getProperty("replay.cases"))
        } finally {
            System.getProperties().stringPropertyNames().filter { it.startsWith("replay.") }
                .forEach { System.clearProperty(it) }
            given.forEach { (key, value) -> System.setProperty(key, value) }
            dir.deleteRecursively()
        }
    }

    /**
     * Types [words] after [prefix], each with the taps of its letters or at the key map's points, each ended with Space
     * (keyboards project, phase 6), and returns the field at the end with the decisions about the first word, and every
     * revision made on the way.
     */
    private fun typeStretch(
        replay: DevSetReplay,
        prefix: String,
        words: List<Pair<String, List<Pair<Float, Float>>?>>,
    ): DevSetReplay.Result {
        val stretch = replay.stretch(prefix)
        val first = words.map { (word, taps) -> stretch.word(word, taps) }.first()
        return DevSetReplay.Result(
            text = stretch.text,
            word = first.word,
            taken = first.taken,
            capital = first.capital,
            earlier = first.earlier,
            hadTaps = first.hadTaps,
            decision = first.decision,
            revised = stretch.revisions.joinToString().ifEmpty { null },
        )
    }

    /** The continuation of every case a `{case id: {"next": "..."}}` file gives one for (phase 6). */
    private fun readContinuations(file: File): Map<String, String> =
        Json.parseToJsonElement(file.readText()).jsonObject.mapNotNull { (id, entry) ->
            ((entry as? JsonObject)?.str("next"))?.takeIf { it.isNotBlank() }?.let { id to it.trim() }
        }.toMap()

    // The two halves of the replay that run on a clean checkout, so the seam and the editor model stay honest
    // without the project's files.

    @Test
    @CleanCheckout
    fun `the provider decides on the JVM from the shipped files`() {
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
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
        assertEquals(0, host.contextReads, "the suggestion path read around the host")

        // With multilingual typing on, the provider asks the host for the subtype list too (since the apostrophe pairs;
        // it asked the app before, inside a runCatching that hid the failure). Set back afterwards: the replay, in the
        // same JVM, reads the same settings.
        val multilingualWas = prefs.suggestion.multilingualTyping.get()
        runBlocking { prefs.suggestion.multilingualTyping.set(true) }
        try {
            assertTrue(prefs.suggestion.multilingualTyping.get(), "the test's own settings take a change")
            taken("say ", "hello")
            assertEquals(0, host.contextReads, "the subtype list read around the host")
        } finally {
            runBlocking { prefs.suggestion.multilingualTyping.set(multilingualWas) }
        }
        // And the count sees a read that goes around the host, inside a runCatching as the provider's would be.
        runCatching { host.appContext }
        assertEquals(1, host.contextReads, "a read around the host went uncounted")
    }

    /**
     * The English corrector weighs the words before only as far back as the sentence goes (keyboards project,
     * phase 3): a colon ends them, so the no-context replay's lead-in leaves it none, and so does a line break.
     */
    @Test
    @CleanCheckout
    fun `the corrector reads no word before the lead-in or a line break`() {
        val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
        val provider = LatinLanguageProvider(ShippedHost(prefs))
        fun decisionAfter(prefix: String, word: String = "storu"): AutoCommitGate.Decision? {
            val text = prefix + word
            val composing = EditorRange(prefix.length, text.length)
            val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            provider.lastDecision = null
            runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
            return provider.lastDecision
        }
        // Read as a word before, `note` is one the tables follow, so the cases below differ only by the walk.
        assertEquals(true, assertNotNull(decisionAfter("Note ")).hasContext, "after `Note `")
        assertEquals(true, assertNotNull(decisionAfter("we read ")).hasContext, "after `we read `")
        assertEquals(false, assertNotNull(decisionAfter(NO_CONTEXT_LEAD_IN)).hasContext, "after `$NO_CONTEXT_LEAD_IN`")
        assertEquals(false, assertNotNull(decisionAfter("we read\n")).hasContext, "after a line break")
        assertEquals(false, assertNotNull(decisionAfter("")).hasContext, "in an empty field")
    }

    @Test
    @CleanCheckout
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

    // ── The comparison with a reference ────────────────────────────────────────────────────────────────

    /**
     * The outcome and category tables for [cases], and with a [reference] the agreement with it, every case
     * whose text differs from it, and the reference trials set aside.
     */
    private fun StringBuilder.appendComparison(
        cases: List<Case>,
        results: Map<String, DevSetReplay.Result>,
        outcomes: Map<String, String?>,
        reference: Map<String, Trial>?,
    ) {
        val shared = reference?.let { trials -> cases.filter { it.id in trials } } ?: cases
        val sharedSet = shared.toSet()
        // Both columns over the cases both sides have, and the replay's own total beside them when the
        // reference has fewer: a rate over 912 cases set against one over 757 compares nothing.
        val refOutcomes = reference?.let { trials ->
            shared.associate { it.id to trials[it.id]?.text500?.let { text -> classify(it, text) } }
        }
        val alsoAll = refOutcomes != null && shared.size < cases.size
        if (refOutcomes != null) {
            appendLine(
                "Both columns count the ${shared.size} cases both sides have" +
                    (if (alsoAll) "; the last column is the replay on all ${cases.size}." else ".") +
                    " A failed reference trial stays in its column's count, as `score.py` keeps it.",
            )
            appendLine()
        }
        val heads =
            listOfNotNull("Replay", "Reference".takeIf { refOutcomes != null }, "Replay, all cases".takeIf { alsoAll })
        appendLine("| Outcome | ${heads.joinToString(" | ")} |")
        appendLine("| --- |" + " ---: |".repeat(heads.size))
        val noisy = cases.any { it.noisyInput != null }
        for ((label, intent, outcome) in OUTCOMES) {
            if (outcome == "noise_kept" && !noisy) continue
            fun group(of: List<Case>) = of.filter { (it.intent == "correct") == (intent == "correct") }
            val cells = listOfNotNull(
                rate(group(shared).count { outcomes[it.id] == outcome }, group(shared).size),
                refOutcomes?.let { o -> rate(group(shared).count { o[it.id] == outcome }, group(shared).size) },
                if (alsoAll) rate(group(cases).count { outcomes[it.id] == outcome }, group(cases).size) else null,
            )
            appendLine("| $label | ${cells.joinToString(" | ")} |")
        }
        appendLine()

        appendLine("| Intent | Category | Measure | ${heads.joinToString(" | ")} |")
        appendLine("| --- | --- | --- |" + " ---: |".repeat(heads.size))
        val categories = cases.groupBy { it.intent to it.category }
            .toSortedMap(compareBy<Pair<String, String>> { it.first != "correct" }.thenBy { it.second })
        for ((key, group) in categories) {
            val measure = if (key.first == "correct") "fixed" else "harmed"
            val inShared = group.filter { it in sharedSet }
            val cells = listOfNotNull(
                rate(inShared.count { outcomes[it.id] == measure }, inShared.size),
                refOutcomes?.let { o -> rate(inShared.count { o[it.id] == measure }, inShared.size) },
                if (alsoAll) rate(group.count { outcomes[it.id] == measure }, group.size) else null,
            )
            appendLine("| ${key.first} | ${key.second} | $measure | ${cells.joinToString(" | ")} |")
        }

        if (reference == null) return
        val reliable = shared.filter { reference.getValue(it.id).unreliable == null }
        val setAside = shared - reliable.toSet()
        fun agreeing(of: List<Case>) =
            of.count { sameText(results.getValue(it.id).text, reference.getValue(it.id).text500) }
        val differ = reliable.filter { !sameText(results.getValue(it.id).text, reference.getValue(it.id).text500) }
        appendLine()
        appendLine(
            fmt(
                "Agreement with the reference: %d of %d compared trials (%.1f%%); %d of %d reliable trials (%.1f%%). " +
                    "%d replayed cases are not in the reference.",
                agreeing(shared), shared.size, percent(agreeing(shared), shared.size),
                agreeing(reliable), reliable.size, percent(agreeing(reliable), reliable.size),
                cases.size - shared.size,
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
        appendLine("Reference trials set aside as unreliable (${setAside.size}):")
        appendLine()
        appendLine("| Case | Why | Prefix + [typed] | Replay | Reference | Same text |")
        appendLine("| --- | --- | --- | --- | --- | --- |")
        for (case in setAside) {
            val ours = results.getValue(case.id)
            val theirs = reference.getValue(case.id)
            appendLine(
                "| ${case.id} | ${theirs.unreliable} | `${case.shown}` | ${cell(ours.text, case)} | " +
                    "${cell(theirs.text500, case)} | ${yesNo(sameText(ours.text, theirs.text500))} |",
            )
        }
    }

    // ── The confidence gate, the strengths and the tuned numbers (keyboards project, phase 3) ─────────────

    /**
     * The share of the corrector's silent changes that are right against the confidence they had, from a pass
     * with the gate open ([open]), over the decisions [which] picks: a change is the corrector's when Space took
     * the lead it put forward. A threshold keeps the changes at or above it, so the band below each row is what
     * lowering the threshold to that row adds — the changes at the margin, which the thresholds are chosen by.
     * [marks] are the thresholds that ship, by strength.
     */
    private fun StringBuilder.appendConfidenceCurve(
        title: String,
        cases: List<Case>,
        open: Map<String, DevSetReplay.Result>,
        which: (AutoCommitGate.Decision) -> Boolean,
        marks: List<Pair<String, Double>>,
    ) {
        class Change(val confidence: Double, val right: Boolean)
        val changes = cases.mapNotNull { case ->
            val result = open.getValue(case.id)
            val decision = result.decision?.takeIf(which) ?: return@mapNotNull null
            if (result.taken?.equals(decision.lead, ignoreCase = true) != true) return@mapNotNull null
            Change(decision.confidence, classify(case, result.text) == "fixed")
        }
        val rightOpen = changes.count { it.right }
        appendLine(
            "$title ${changes.size} silent changes with the gate open, $rightOpen right. Thresholds: " +
                marks.joinToString { (name, t) -> "$name ${fmt("%.2f", t)}" } + ".",
        )
        appendLine()
        appendLine("| Threshold | Changes kept | Right | Precision | Recall | Band up to the next row |")
        appendLine("| ---: | ---: | ---: | ---: | ---: | ---: |")
        val step = CURVE_STEP
        for (t in (CURVE_FROM..CURVE_TO).map { it * step }) {
            val kept = changes.filter { it.confidence >= t }
            val band = changes.filter { it.confidence >= t && it.confidence < t + step }
            val here = marks.filter { (_, m) -> m >= t - 1e-9 && m < t + step - 1e-9 }
            val marker = here.joinToString("") { (name, m) ->
                if (kotlin.math.abs(m - t) < 1e-9) " ← $name" else " ← $name at ${fmt("%.2f", m)}"
            }
            appendLine(
                fmt(
                    "| %.2f%s | %d | %d | %.1f%% | %.1f%% | %d/%d |",
                    t, marker, kept.size, kept.count { it.right }, percent(kept.count { it.right }, kept.size),
                    percent(kept.count { it.right }, rightOpen), band.count { it.right }, band.size,
                ),
            )
        }
        appendLine()
        appendLine("Recall is the share of the open gate's right changes a threshold keeps.")
    }

    /**
     * The outcomes at each strength, as written and with no words before, and whether what each one changes,
     * fixes and harms is part of what the next looser one does.
     */
    private fun StringBuilder.appendStrengths(
        cases: List<Case>,
        noneCases: List<Case>,
        levels: List<AutoCorrectStrength>,
        byStrength: Map<AutoCorrectStrength, Pair<Pass, Pass>>,
        shipped: CorrectionReaders.Tuning,
    ) {
        appendLine("## The strengths (phase 3)")
        appendLine()
        appendLine(
            "Each strength keeps the readings and the rule that puts one forward, and moves only the confidence " +
                "the lead needs: with words before / with none.",
        )
        for ((label, of, pick) in listOf(
            Triple("As written (${cases.size} cases)", cases) { p: Pair<Pass, Pass> -> p.first },
            Triple("With no words before (${noneCases.size} cases)", noneCases) { p: Pair<Pass, Pass> -> p.second },
        )) {
            appendLine()
            appendLine("$label:")
            appendLine()
            appendLine("| Strength | Thresholds | Fixed | Missed | Wrong word | Harmed | Preserved | Taken at Space |")
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
            val passes = levels.map { pick(byStrength.getValue(it)) }
            for ((level, pass) in levels.zip(passes)) {
                val counts = counts(of, pass)
                appendLine(
                    "| $level | " +
                        "${fmt("%.2f / %.2f", shipped.threshold(level, true), shipped.threshold(level, false))} | " +
                        listOf("fixed", "missed", "wrong_replacement", "harmed", "preserved").joinToString(" | ") {
                            "${counts[it] ?: 0}"
                        } + " | ${takenBy(pass).size} |",
                )
            }
            val fixed = passes.map { pass ->
                of.filter { classify(it, pass.results.getValue(it.id).text) == "fixed" }.map { it.id }.toSet()
            }
            val bad = passes.map { pass ->
                of.filter { classify(it, pass.results.getValue(it.id).text) in BAD }.map { it.id }.toSet()
            }
            appendLine()
            appendLine("- Taken at Space, the same word: ${nestLine(passes.map(::takenBy))}")
            appendLine("- Fixed: ${nestLine(fixed)}")
            appendLine("- Wrong word or harmed: ${nestLine(bad)}")
        }
    }

    /**
     * Each of the decision's tuned numbers moved by [SENSITIVITY_FACTORS] on its own, the rest as shipped, and
     * what that does to the outcomes as written and with no words before.
     */
    private fun StringBuilder.appendSensitivity(
        cases: List<Case>,
        noneCases: List<Case>,
        shipped: CorrectionReaders.Tuning,
        main: Pass,
        none: Pass,
        moved: List<Moved>,
    ) {
        appendLine("## How much hangs on each tuned number (phase 3)")
        appendLine()
        appendLine(
            "Each number of `CorrectionReaders.Tuning` scaled on its own, the rest as shipped, at the default " +
                "strength. Fixed, wrong word and harmed as written (${cases.size} cases), then with no words before " +
                "(${noneCases.size}); the change from the shipped value in brackets.",
        )
        appendLine()
        appendLine("| Number | × | Value | Fixed | Wrong | Harmed | Fixed, none | Wrong, none | Harmed, none |")
        appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        val base = counts(cases, main)
        val baseNone = counts(noneCases, none)
        fun cells(now: Map<String, Int>, was: Map<String, Int>) =
            listOf("fixed", "wrong_replacement", "harmed").joinToString(" | ") {
                val n = now[it] ?: 0
                val d = n - (was[it] ?: 0)
                if (d == 0) "$n" else fmt("%d (%+d)", n, d)
            }
        appendLine("| as shipped | 1 | — | ${cells(base, base)} | ${cells(baseNone, baseNone)} |")
        for (row in moved) {
            appendLine(
                "| ${row.tuned.name} | ${row.factor} | ${number(row.tuned.valueOf(row.tuning))} | " +
                    "${cells(counts(cases, row.main), base)} | ${cells(counts(noneCases, row.none), baseNone)} |",
            )
        }
    }

    private fun counts(of: List<Case>, pass: Pass): Map<String, Int> =
        of.mapNotNull { classify(it, pass.results.getValue(it.id).text) }.groupingBy { it }.eachCount()

    /** The cases where Space took a correction, each with the word it took. */
    private fun takenBy(pass: Pass): Set<String> =
        pass.results.mapNotNull { (id, r) -> r.taken?.let { "$id→$it" } }.toSet()

    private fun nests(sets: List<Set<String>>) =
        sets.zipWithNext().all { (stricter, looser) -> looser.containsAll(stricter) }

    private fun nestLine(sets: List<Set<String>>): String {
        val sizes = sets.joinToString(" ⊆ ") { "${it.size}" }
        if (nests(sets)) return "$sizes, each part of the next."
        val outside = sets.zipWithNext().flatMap { (stricter, looser) -> stricter - looser }
        return "$sizes, but not nested: ${outside.joinToString()}."
    }

    private fun number(x: Number): String =
        if (x is Int) "$x" else BigDecimal(x.toDouble()).round(MathContext(3)).stripTrailingZeros().toPlainString()

    // ── Classification, as benchmark/runner/score.py does it ─────────────────────────────────────────────

    private fun classify(case: Case, text: String?): String? {
        if (text == null) return null
        // With a continuation (phase 6), the boundary, the next words and a final Space follow the word.
        val tail = if (case.next != null) case.boundary + case.next + " " else case.boundary
        val finalBoundary = if (case.next != null) " " else case.boundary
        val full = case.acceptable.map { nfc(case.prefix + it + tail) }.toSet()
        val unchanged = nfc(case.noisyInput?.let { it + finalBoundary } ?: (case.prefix + case.typed + tail))
        val t = nfc(text)
        return if (case.intent == "correct") {
            when (t) {
                in full -> "fixed"
                unchanged -> "missed"
                else -> "wrong_replacement"
            }
        } else {
            when (t) {
                in full -> "preserved"
                unchanged -> if (case.noisyInput != null) "noise_kept" else "harmed"
                else -> "harmed"
            }
        }
    }

    /** Whether [file] is an emulator run's `results.jsonl`, which has its `manifest.json` beside it. */
    private fun isRun(file: File) = File(file.parentFile, "manifest.json").isFile

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)

    private fun sameText(a: String?, b: String?) = a != null && b != null && nfc(a) == nfc(b)

    private fun percent(n: Int, d: Int) = if (d == 0) 0.0 else n * 100.0 / d

    // ── The files a replay writes ───────────────────────────────────────────────────────────────────────

    /** Results in the runner's shape, so a later replay or `score.py` can read them as a reference. */
    private fun writeResults(
        file: File,
        cases: List<Case>,
        pass: Pass,
        outcomes: Map<String, String?>,
        nearThreshold: Set<Case>?,
    ) = file.writeText(
        cases.joinToString("\n", postfix = "\n") { case ->
            val result = pass.results.getValue(case.id)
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
                    nearThreshold?.let { put("near_threshold", case in it) }
                    put("ms", fmt("%.2f", pass.millis.getValue(case.id)).toDouble())
                    result.decision?.let { put("decision", decisionJson(it)) }
                    result.revised?.let { put("revised", it) }
                }
            }.toString()
        },
    )

    /** The cases with the confidence gate open: every change the corrector would make (phase 3). */
    private fun writeOpenGate(file: File, cases: List<Case>, open: Pass) = file.writeText(
        cases.joinToString("\n", postfix = "\n") { case ->
            val result = open.results.getValue(case.id)
            buildJsonObject {
                put("case_id", case.id)
                put("text", result.text)
                put("outcome", classify(case, result.text))
                put("taken", result.taken)
                result.decision?.let { put("decision", decisionJson(it)) }
            }.toString()
        },
    )

    /**
     * A corrector decision for a results file (keyboards project, phase 3). The confidence is "inf" when no other
     * reading was there to lead, and the rival is left out then.
     */
    private fun decisionJson(d: AutoCommitGate.Decision) = buildJsonObject {
        fun num(x: Double) = if (x.isFinite()) JsonPrimitive(fmt("%.3f", x).toDouble()) else JsonPrimitive("inf")
        put("lead", d.lead)
        put("path", d.path.name)
        put("confidence", num(d.confidence))
        put("score", num(d.score))
        if (d.rival.isFinite()) put("rival", num(d.rival))
        put("letters", d.word.length)
        put("words_before", d.hasContext)
    }

    private fun rate(n: Int, d: Int) = if (d == 0) "0/0" else fmt("%d/%d (%.0f%%)", n, d, percent(n, d))

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    private fun yesNo(yes: Boolean) = if (yes) "yes" else "no"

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
                // Noisy taps are meant to reach other keys now and then (`score.py`'s `noisy_taps`).
                if (r["input_matches"]?.jsonPrimitive?.booleanOrNull == false && r["tap_offsets"] == null) {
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
        val asTyped = nfc(case.prefix + case.typed + case.boundary + case.next?.let { "$it " }.orEmpty())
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
        result.decision?.let { d ->
            add(
                if (d.confidence.isFinite()) {
                    fmt("put forward `%s` by %s at %.2f", d.lead, d.path, d.confidence)
                } else {
                    "put forward `${d.lead}` by ${d.path}, unrivalled"
                },
            )
        }
    }.joinToString(", ")

    /** The part of a field after the case's prefix, quoted, so a table cell shows what Space wrote. */
    private fun cell(text: String?, case: Case): String = when {
        text == null -> "—"
        text.startsWith(case.prefix) -> "`${text.substring(case.prefix.length)}`"
        else -> "`$text`"
    }

    private companion object {
        /** Every squared key distance scaled by these, in turn, to find decisions within 2 % of a threshold. */
        val NEAR_THRESHOLD_SCALES = listOf(0.98, 1.02)

        /**
         * The runner's `--context none` (`benchmark/runner/conditions.py`): every case typed after this lead-in,
         * which leaves no word before the typed one, leaving out the kinds of case whose right answer is the
         * words before — capitals that depend on meaning, look-alikes of contractions, a word typed earlier in
         * the same field, and real-word typos; and the apostrophe pairs' cases, a missing apostrophe and the plain
         * word meant (`benchmark/corpus/dev-apostrophe-en-US.jsonl`).
         */
        const val NO_CONTEXT_LEAD_IN = "Note: "
        val NEEDS_CONTEXT = listOf(
            "capital_by_meaning", "contraction_neighbor", "field_repeat", "real_word", "apostrophe_missing",
            "apostrophe_lookalike",
        )

        /** The learning replay's timing on the full store: turns of each state, and history sentences typed on it. */
        const val FULL_STORE_ROUNDS = 3
        const val FULL_STORE_SENTENCES = 100

        val OUTCOMES = listOf(
            Triple("Typos fixed", "correct", "fixed"),
            Triple("Missed", "correct", "missed"),
            Triple("Wrong word", "correct", "wrong_replacement"),
            Triple("Correct text harmed", "preserve", "harmed"),
            Triple("Noisy slip kept in a word to keep", "preserve", "noise_kept"),
            Triple("Preserved", "preserve", "preserved"),
        )

        /** The outcomes that are a change for the worse. */
        val BAD = setOf("wrong_replacement", "harmed")

        /** The confidence curve's rows: from CURVE_FROM to CURVE_TO steps of CURVE_STEP nats. */
        const val CURVE_STEP = 0.25
        const val CURVE_FROM = -4
        const val CURVE_TO = 12

        /** Each tuned number is scaled by these in turn, the rest as shipped. */
        val SENSITIVITY_FACTORS = listOf(0.5, 0.75, 1.25, 1.5)

        val TUNED = listOf(
            Tuned("keepScore", { it.keepScore }) { t, f -> t.copy(keepScore = t.keepScore * f) },
            Tuned("keepPerLetter", { it.keepPerLetter }) { t, f -> t.copy(keepPerLetter = t.keepPerLetter * f) },
            Tuned("minConfidence", { it.minConfidence }) { t, f -> t.copy(minConfidence = t.minConfidence * f) },
            Tuned("noContextOffset", { it.noContextOffset }) { t, f ->
                t.copy(noContextOffset = t.noContextOffset * f)
            },
            Tuned("slipCost", { it.slipCost }) { t, f -> t.copy(slipCost = t.slipCost * f) },
            Tuned("doubledLetterCost", { it.doubledLetterCost }) { t, f ->
                t.copy(doubledLetterCost = t.doubledLetterCost * f)
            },
            Tuned("cutShortCost", { it.cutShortCost }) { t, f -> t.copy(cutShortCost = t.cutShortCost * f) },
            Tuned("otherEditCost", { it.otherEditCost }) { t, f -> t.copy(otherEditCost = t.otherEditCost * f) },
            Tuned("contextWeight", { it.contextWeight }) { t, f -> t.copy(contextWeight = t.contextWeight * f) },
            Tuned("contextReference", { it.contextReference }) { t, f ->
                t.copy(contextReference = t.contextReference * f)
            },
            Tuned("contextCap", { it.contextCap }) { t, f -> t.copy(contextCap = t.contextCap * f) },
            Tuned("tripleMinCount", { it.tripleMinCount }) { t, f ->
                t.copy(tripleMinCount = (t.tripleMinCount * f).roundToInt())
            },
            Tuned("capitalMinCount", { it.capitalMinCount }) { t, f ->
                t.copy(capitalMinCount = (t.capitalMinCount * f).roundToInt())
            },
            Tuned("capitalRatio", { it.capitalRatio }) { t, f -> t.copy(capitalRatio = t.capitalRatio * f) },
            // Two words typed as one (phase 7).
            Tuned("splitCost", { it.splitCost }) { t, f -> t.copy(splitCost = t.splitCost * f) },
            Tuned("spaceLetterCost", { it.spaceLetterCost }) { t, f ->
                t.copy(spaceLetterCost = t.spaceLetterCost * f)
            },
            Tuned("splitMinPair", { it.splitMinPair }) { t, f -> t.copy(splitMinPair = t.splitMinPair * f) },
        )
    }
}

private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
