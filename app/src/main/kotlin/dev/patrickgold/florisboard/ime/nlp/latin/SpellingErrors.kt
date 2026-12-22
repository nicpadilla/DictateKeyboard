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

import org.apache.commons.codec.language.DoubleMetaphone

/**
 * What it costs to read the typed English word [typed] (folded) as a dictionary word up to two edits away: the
 * spelling-error model behind the two-edit reading of [CorrectionReaders.decide] (keyboards project, phase 5).
 *
 * Each edit costs what the one-edit readings charge for its kind ([CorrectionReaders.Tuning]): a letter typed
 * twice or one left single, a transposition, a missing or an extra letter beside its neighbour, a vowel for
 * another vowel. A letter read as another key costs what the tap says, where there is one: as much as the beam
 * charges ([TouchScoring]), so a tap near the edge of the meant key costs little. That is the second error real
 * taps add to a misspelling (`grammer` tapped as `grammee`), which neither the beam, reading the taps letter by
 * letter, nor the one-edit readings of the typed string reach. The second edit costs
 * [CorrectionReaders.Tuning.secondEditCost] more. Whether a word sounds like the typed one (Double Metaphone, Apache
 * Commons Codec) is a separate question, [soundsAlike], which the decision asks only of a word that could lead.
 *
 * [points] are the taps as [TouchBeamDecoder.decode] takes them, one for each letter of [typed], or null; [layout]
 * the keys they were read against.
 */
internal class SpellingErrors(
    private val typed: String,
    points: FloatArray?,
    layout: KeyProximityInfo.Layout?,
    private val sqDistance: (Char, Char) -> Float?,
    private val tuning: CorrectionReaders.Tuning,
) {
    private val n = typed.length

    /** The cost of reading the letter typed at each position as each of `a`–`z`: the substitutions. */
    private val substitutions: Array<DoubleArray>

    /** The cost of each typed letter being one too many. */
    private val extras = DoubleArray(n) { i -> extra(i) }

    private val sounds by lazy { DoubleMetaphone().apply { maxCodeLen = SOUND_CODE_LENGTH } }
    private val typedSounds by lazy { codes(typed) }

    // One alignment at a time: the two tables are kept for the next candidate.
    private var costs = DoubleArray(0)
    private var edits = IntArray(0)

    init {
        val taps = points?.takeIf { layout != null && it.size == 2 * n }
        substitutions = Array(n) { i ->
            val x = taps?.get(2 * i) ?: Float.NaN
            val y = taps?.get(2 * i + 1) ?: Float.NaN
            val tap = if (layout == null || x.isNaN() || y.isNaN()) null else Tap(x, y, layout.nearestSqDistance(x, y))
            DoubleArray(ALPHABET_SIZE) { k -> substitution(i, 'a' + k, tap, layout) }
        }
    }

    /** Where a letter's tap landed, and how far that was from the nearest key of all. */
    private class Tap(val x: Float, val y: Float, val nearest: Float)

    /**
     * The cost, in [TouchScoring]'s nats, of [cand] having been meant where [typed] was typed: the cheapest
     * alignment of the two, then the second edit's surcharge.
     */
    fun cost(cand: String): Double {
        val m = cand.length
        val width = m + 1
        if (costs.size < (n + 1) * width) {
            costs = DoubleArray((n + 1) * width)
            edits = IntArray((n + 1) * width)
        }
        costs[0] = 0.0
        edits[0] = 0
        for (i in 1..n) {
            costs[i * width] = costs[(i - 1) * width] + extras[i - 1]
            edits[i * width] = i
        }
        for (j in 1..m) {
            costs[j] = costs[j - 1] + missing(cand, j - 1)
            edits[j] = j
        }
        for (i in 1..n) {
            for (j in 1..m) {
                val here = i * width + j
                // The typed letter as it stands, or read as the meant one.
                var bestCost: Double
                var bestEdits: Int
                if (typed[i - 1] == cand[j - 1]) {
                    bestCost = costs[here - width - 1]
                    bestEdits = edits[here - width - 1]
                } else {
                    bestCost = costs[here - width - 1] + substitution(i - 1, cand[j - 1])
                    bestEdits = edits[here - width - 1] + 1
                }
                // One letter too many typed.
                val extra = costs[here - width] + extras[i - 1]
                if (extra < bestCost || extra == bestCost && edits[here - width] + 1 < bestEdits) {
                    bestCost = extra
                    bestEdits = edits[here - width] + 1
                }
                // One letter left out.
                val left = costs[here - 1] + missing(cand, j - 1)
                if (left < bestCost || left == bestCost && edits[here - 1] + 1 < bestEdits) {
                    bestCost = left
                    bestEdits = edits[here - 1] + 1
                }
                // Two letters the wrong way round.
                if (i > 1 && j > 1 && typed[i - 1] == cand[j - 2] && typed[i - 2] == cand[j - 1] &&
                    typed[i - 1] != typed[i - 2]
                ) {
                    val swap = costs[here - 2 * width - 2] + tuning.slipCost
                    if (swap < bestCost || swap == bestCost && edits[here - 2 * width - 2] + 1 < bestEdits) {
                        bestCost = swap
                        bestEdits = edits[here - 2 * width - 2] + 1
                    }
                }
                costs[here] = bestCost
                edits[here] = bestEdits
            }
        }
        val end = n * width + m
        return costs[end] + tuning.secondEditCost * (edits[end] - 1).coerceAtLeast(0)
    }

    /** Whether [cand] shares a primary or an alternate Double Metaphone code with the typed word. */
    fun soundsAlike(cand: String): Boolean {
        val mine = typedSounds
        if (mine.isEmpty()) return false
        return codes(cand).any { it in mine }
    }

    private fun codes(word: String): Set<String> {
        val letters = word.filter { it.isLetter() }
        if (letters.isEmpty()) return emptySet()
        return setOfNotNull(
            sounds.doubleMetaphone(letters)?.takeIf { it.isNotEmpty() },
            sounds.doubleMetaphone(letters, true)?.takeIf { it.isNotEmpty() },
        )
    }

    private fun substitution(i: Int, meant: Char): Double {
        val k = meant - 'a'
        return if (k in 0 until ALPHABET_SIZE) substitutions[i][k] else substitution(i, meant, null, null)
    }

    /**
     * A letter read as [meant]: what the [tap] at [i] says about that key when there is one, a near key or another
     * vowel as a slip, anything else as a far key.
     */
    private fun substitution(i: Int, meant: Char, tap: Tap?, layout: KeyProximityInfo.Layout?): Double {
        val t = typed[i]
        if (t == meant) return 0.0
        var cost = tuning.otherEditCost
        val keys = sqDistance(t, meant)
        if ((t in CorrectionReaders.VOWELS && meant in CorrectionReaders.VOWELS) ||
            keys != null && keys <= CorrectionReaders.NEAR_KEY_SQ
        ) {
            cost = tuning.slipCost
        }
        if (tap != null && layout != null) {
            val key = layout.indexOf(meant)
            if (key >= 0) {
                val excess = layout.sqDistance(key, tap.x, tap.y) - tap.nearest
                cost = minOf(cost, excess / (2.0 * TouchScoring.TOUCH_SIGMA2))
            }
        }
        return cost
    }

    /** The letter typed at [i] is one too many: typed twice, beside a neighbouring key, or anywhere. */
    private fun extra(i: Int): Double {
        val t = typed[i]
        val around = listOfNotNull(typed.getOrNull(i - 1), typed.getOrNull(i + 1))
        return when {
            around.any { it == t } -> tuning.doubledLetterCost
            around.any { (sqDistance(it, t) ?: Float.MAX_VALUE) <= CorrectionReaders.NEAR_KEY_SQ } -> tuning.slipCost
            else -> tuning.otherEditCost
        }
    }

    /**
     * The letter at [j] of the meant word was left out: an apostrophe, one of a pair typed once, or any other.
     *
     * One of a pair typed once costs what a key pressed twice costs, where the one-edit readings of
     * [CorrectionReaders.decide] charge any missing letter [CorrectionReaders.Tuning.slipCost]. Both were measured the
     * other way on the development and correct-text replays (October 14), and each lost: at the slip cost here, five
     * words misspelt twice are no longer fixed (`expecialy`, `sucessot`, `aprecaite`, and with noisy taps `posrssion`
     * and `emnarass`); at the doubled cost there, a word with the letter doubled overtakes the fix (`jewellery` for
     * `jewelery`, `butter` for `buter`) and a name is changed (`Monson`). Two errors are the mark of a speller unsure
     * of the word, whose commonest doubt is a double letter; one missing letter is as often a slip of another word.
     */
    private fun missing(cand: String, j: Int): Double = when {
        cand[j] == '\'' || cand[j] == '’' -> tuning.missingApostropheCost
        cand[j] == cand.getOrNull(j - 1) || cand[j] == cand.getOrNull(j + 1) -> tuning.doubledLetterCost
        else -> tuning.slipCost
    }

    private companion object {
        const val ALPHABET_SIZE = 26

        /** As long as the codes the offline check compared (`benchmark/analysis/phase5`). */
        const val SOUND_CODE_LENGTH = 6
    }
}
