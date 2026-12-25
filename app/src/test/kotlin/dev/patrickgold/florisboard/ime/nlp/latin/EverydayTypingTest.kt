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
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Autocorrect as someone typing English meets it: a few hundred everyday sentences typed word by word into
 * [LatinLanguageProvider.suggest], on the shipped word list and tables, once as written and once with a slip in each
 * word. What Space takes is compared with the word the sentence has there.
 *
 * `DevSetReplayTest` measures far more, on cases that are not in this repository, and passes without them. This one runs
 * everywhere, so that a change which makes everyday typing worse fails a build. The sentences played no part in tuning
 * anything. The floors and ceilings are ratchets a little outside what was measured when they were set, which stands
 * beside each: move one only on purpose, with the reason.
 */
class EverydayTypingTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val host by lazy { ShippedHost(prefs) }
    private val provider by lazy {
        LatinLanguageProvider(host).also { runBlocking { it.readApostropheTables().join() } }
    }

    /** One word of a sentence, with everything before it. */
    private class Word(val before: String, val text: String, val next: String?)

    private val words: List<Word> by lazy {
        val lines = checkNotNull(javaClass.getResource("/everyday-sentences-en.txt")).readText().lines()
        lines.filter { it.isNotBlank() && !it.startsWith("#") }.flatMap { line ->
            val sentence = line.substringAfter('\t')
            val found = WORD.findAll(sentence).toList()
            found.mapIndexed { i, match ->
                // Only a word right after a space can revise this one.
                val next = found.getOrNull(i + 1)?.takeIf { it.range.first == match.range.last + 2 }
                Word(sentence.substring(0, match.range.first), match.value, next?.value)
            }
        }
    }

    // The decoder needs a keyboard; the evaluation's own stands in for one, at one pixel a key width.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.forget()
    }

    private fun content(before: String, word: String): EditorContent {
        val text = before + word
        val composing = EditorRange(before.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
    }

    /** What stands in the field after [typed] and a space, each letter tapped in the middle of its key. */
    private fun afterSpace(before: String, typed: String): String {
        tap(typed)
        val strip = runBlocking {
            provider.suggest(Subtype.DEFAULT, content(before, typed), provider.maxCandidates, true, true)
        }
        return strip.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString() ?: typed
    }

    /** What [typed], kept at its own space, is revised into once [next] follows it, or null. */
    private fun revisedBefore(before: String, typed: String, next: String): String? {
        tap(typed)
        TouchTrace.wordEnded()
        tap(next)
        return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content("$before$typed ", next)) }?.revised
    }

    private fun tap(typed: String) {
        TouchTrace.reset()
        for (ch in typed) {
            val centre = EvalKeyboard.centres[ch.lowercaseChar()]
            if (centre != null) TouchTrace.pendingTap(centre.first, centre.second) else TouchTrace.markPendingExact()
            TouchTrace.commit(ch.toString())
        }
    }

    @Test
    fun `sentences typed right stay as they are`() {
        val changed = ArrayList<String>()
        for (word in words) {
            val taken = afterSpace(word.before, word.text)
            if (taken != word.text) {
                changed.add("${word.before.takeLast(30)}[${word.text} > $taken]")
            } else if (word.next != null) {
                revisedBefore(word.before, word.text, word.next)?.let {
                    changed.add("${word.before.takeLast(30)}[${word.text} > $it] ${word.next}")
                }
            }
        }
        println("everyday typing: ${words.size} words typed right, ${changed.size} changed")
        changed.forEach { println("  $it") }
        assertTrue(words.size > 2_000, "only ${words.size} words read")
        assertTrue(changed.size <= MAX_CHANGED, "${changed.size} words typed right were changed: $changed")
        assertEquals(0, host.contextReads, "a read went around LatinLanguageProvider.Host")
    }

    @Test
    fun `a slip is mostly put right, and seldom made worse`() {
        val rng = Random(SEED)
        val known = EvalKeyboard.readDict("en.json").keys
        val slips: Map<String, (String) -> String?> = mapOf(
            "two letters swapped" to { word ->
                val at = (0 until word.length - 1).filter { word[it] != word[it + 1] }.randomOrNull(rng)
                at?.let { word.substring(0, it) + word[it + 1] + word[it] + word.substring(it + 2) }
            },
            "a key beside" to { word ->
                val at = rng.nextInt(word.length)
                word.replaceRange(at, at + 1, EvalKeyboard.neighbours.getValue(word[at]).random(rng).toString())
            },
            "a letter left out" to { word ->
                if (word.length < 4) null else rng.nextInt(1, word.length).let { word.removeRange(it, it + 1) }
            },
            "a letter doubled" to { word ->
                rng.nextInt(word.length).let { word.substring(0, it + 1) + word.substring(it) }
            },
        )
        for ((kind, slip) in slips) {
            var typedWrong = 0
            var fixed = 0
            val worse = ArrayList<String>()
            for (word in words) {
                if (word.text.length < 3 || word.text.any { it !in 'a'..'z' }) continue
                // A slip that spells another word is another problem, as is one that spells the same.
                val typed = slip(word.text)?.takeIf { it !in known } ?: continue
                typedWrong++
                when (val taken = afterSpace(word.before, typed)) {
                    word.text -> fixed++
                    typed -> Unit
                    else -> worse.add("$typed > $taken")
                }
            }
            val fixedShare = fixed * 100.0 / typedWrong
            val worseShare = worse.size * 100.0 / typedWrong
            println(
                "everyday typing: %s, %d words: %.1f %% put right, %.1f %% made another word %s"
                    .format(Locale.ROOT, kind, typedWrong, fixedShare, worseShare, worse.take(12)),
            )
            val limits = LIMITS.getValue(kind)
            assertTrue(fixedShare >= limits.minFixed, "$kind: only %.1f %% put right".format(Locale.ROOT, fixedShare))
            assertTrue(worseShare <= limits.maxWorse, "$kind: %.1f %% made another word".format(Locale.ROOT, worseShare))
        }
    }

    @Test
    fun `an apostrophe left out is put back`() {
        var typedWithout = 0
        val missed = ArrayList<String>()
        for (word in words) {
            if ('\'' !in word.text.trim('\'')) continue
            // Possessives are left to the user: `Toms` may be two people.
            if (word.text.endsWith("'s") && word.text.dropLast(2).lowercase() !in CONTRACTED_WITH_S) continue
            typedWithout++
            val typed = word.text.replace("'", "")
            val taken = afterSpace(word.before, typed)
            val result = if (taken == typed && word.next != null) {
                revisedBefore(word.before, typed, word.next) ?: taken
            } else {
                taken
            }
            if (result != word.text) missed.add("$typed > $result ${word.next.orEmpty()}")
        }
        val fixedShare = (typedWithout - missed.size) * 100.0 / typedWithout
        println(
            "everyday typing: %d words without their apostrophe: %.1f %% put right, not: %s"
                .format(Locale.ROOT, typedWithout, fixedShare, missed),
        )
        assertTrue(typedWithout > 100, "only $typedWithout such words")
        assertTrue(fixedShare >= MIN_APOSTROPHES, "only %.1f %% of apostrophes put back".format(Locale.ROOT, fixedShare))
    }

    private class Limits(val minFixed: Double, val maxWorse: Double)

    private companion object {
        const val SEED = 20_261_222
        val WORD = Regex("[A-Za-z']+")
        val CONTRACTED_WITH_S = setOf("it", "that", "what", "who", "there", "here", "he", "she", "let", "where", "how")

        /** One when it was set, of 2,442: "the longest you've gone without" became "done". */
        const val MAX_CHANGED = 2

        /** In percent: 95.4 when it was set. The five left were `Id` before a rare verb, `were` and `its`. */
        const val MIN_APOSTROPHES = 93.0

        /**
         * In percent, with what was measured when they were set. A tap in the middle of the wrong key is the hardest
         * slip: nothing but the words around it tells `tood` for "took" from "todo", so with every seven more of them
         * put right one more becomes another word.
         */
        val LIMITS = mapOf(
            "two letters swapped" to Limits(minFixed = 93.0, maxWorse = 2.5), // 96.1 and 1.3
            "a key beside" to Limits(minFixed = 84.0, maxWorse = 4.2), // 87.3 and 3.2
            "a letter left out" to Limits(minFixed = 79.0, maxWorse = 6.5), // 82.5 and 4.3
            "a letter doubled" to Limits(minFixed = 96.0, maxWorse = 0.8), // 97.8 and 0.7
        )
    }
}
