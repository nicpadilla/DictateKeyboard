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

/**
 * What must have gone wrong for one word to be typed where another was meant: how many slips of each kind, and what
 * the taps say about them. Counts and not one cost, so that [CorrectionOdds] can price every kind by itself.
 */
internal data class Slips(
    /** Letters whose tap landed near the meant key; without a tap, letters whose key lies beside it. */
    val misHit: Int = 0,
    /** What the taps of the [misHit] letters speak against the meant keys, together, in nats. */
    val tapCost: Double = 0.0,
    /**
     * Letters typed for another on purpose, likely ones: a vowel for a vowel, or a key beside the meant one, hit well.
     */
    val misspelt: Int = 0,
    /** Letters typed for another that nothing explains. */
    val farOff: Int = 0,
    /** One letter of a pair left out: `comitee`. */
    val leftSingle: Int = 0,
    /** Any other letter left out. */
    val leftOut: Int = 0,
    /** Apostrophes and accents left out, as people leave them out on purpose. */
    val unmarked: Int = 0,
    /** A key pressed twice. */
    val typedTwice: Int = 0,
    /** A letter too many whose key lies beside its neighbour's. */
    val strayBeside: Int = 0,
    /** Any other letter too many. */
    val stray: Int = 0,
    /** Two neighbours the wrong way round, one slip. */
    val swapped: Int = 0,
    /** Whether every slip is a tap near its key, and the word's taps lie close to the meant keys on average. */
    val tapsAgree: Boolean = false,
    /**
     * A rough price of all this in nats, for choosing the few readings worth weighing. Not a weight: it stays as it is
     * when the weights are fitted again, or the fit would change which readings it is made from.
     */
    val cost: Double = 0.0,
) {
    val edits: Int
        get() = mistakes + unmarked

    /** The [edits] nobody makes on purpose. */
    val mistakes: Int
        get() = misHit + misspelt + farOff + leftSingle + leftOut + typedTwice + strayBeside + stray + swapped

    /** The slips of two words typed as one, each with its own. */
    operator fun plus(other: Slips) = Slips(
        misHit = misHit + other.misHit,
        tapCost = tapCost + other.tapCost,
        misspelt = misspelt + other.misspelt,
        farOff = farOff + other.farOff,
        leftSingle = leftSingle + other.leftSingle,
        leftOut = leftOut + other.leftOut,
        unmarked = unmarked + other.unmarked,
        typedTwice = typedTwice + other.typedTwice,
        strayBeside = strayBeside + other.strayBeside,
        stray = stray + other.stray,
        swapped = swapped + other.swapped,
        tapsAgree = (tapsAgree || edits == 0) && (other.tapsAgree || other.edits == 0) && edits + other.edits > 0,
        cost = cost + other.cost,
    )
}

/**
 * Reads the slips between the typed word and the words it may stand for.
 *
 * The cheapest way to line both up decides what happened. A letter read as another is a tap that landed beside its
 * key while the tap speaks against the meant key by less than [MIS_HIT_LIMIT] nats ([TouchScoring]'s measure), else a
 * misspelling: `grammee` for `grammar` may be either, and only the tap knows.
 *
 * A letter the user picked from the long-press popup was meant (NaN in [points], see [TouchTrace]). A word that would
 * change, drop or swap one is no reading at all.
 *
 * @param typed the typed word, folded
 * @param points its taps as [TouchTrace.pointsFor] gives them, or null where it was not typed on the screen
 * @param layout the keys the taps are measured against
 * @param sqDistance the squared distance between two keys ([KeyProximityInfo.normSqDistance])
 */
internal class SlipEvidence(
    private val typed: String,
    points: FloatArray?,
    private val layout: KeyProximityInfo.Layout?,
    private val sqDistance: (Char, Char) -> Float?,
) {
    private val taps = points?.takeIf { it.size == 2 * typed.length }
    private val chosen = BooleanArray(typed.length) { i -> taps != null && taps[2 * i].isNaN() }

    /** How far each tap was from the nearest key of all, or NaN where there is none to measure. */
    private val nearest = FloatArray(typed.length) { i ->
        if (taps == null || layout == null || chosen[i] || layout.indexOf(typed[i]) < 0) {
            Float.NaN
        } else {
            layout.nearestSqDistance(taps[2 * i], taps[2 * i + 1])
        }
    }

    // One word at a time: the tables are kept for the next one.
    private var costs = DoubleArray(0)
    private var moves = ByteArray(0)

    /** The slips that turn [meant], folded, into the typed word, or null when a letter picked on purpose forbids it. */
    fun of(meant: String): Slips? = aligned(meant) { start, rows, columns, cost ->
        if (cost.isInfinite()) null else count(meant, start, rows, columns).copy(cost = cost)
    }

    /** Spelling suggestions need only the cost. Skip the walk back through all the letters. */
    fun costOf(meant: String): Double = aligned(meant) { _, _, _, cost -> cost }

    private inline fun <T> aligned(meant: String, result: (Int, Int, Int, Double) -> T): T {
        val n = typed.length
        val m = meant.length
        var start = 0
        while (start < n && start < m && typed[start] == meant[start]) start++
        var same = 0
        while (same < n - start && same < m - start && typed[n - 1 - same] == meant[m - 1 - same]) same++
        val rows = n - same - start
        val columns = m - same - start
        align(meant, start, rows, columns)
        val cost = costs[(rows + 1) * (columns + 1) - 1]
        // Only begun, and ended too early: cheaper than as many letters left out inside the word.
        return result(start, rows, columns, if (start == n) minOf(cost, CUT_SHORT * (m - n)) else cost)
    }

    /** Fills [costs] and [moves] for the letters between the common beginning, [start] long, and the common end. */
    private fun align(meant: String, start: Int, rows: Int, columns: Int) {
        val width = columns + 1
        if (costs.size < (rows + 1) * width) {
            costs = DoubleArray((rows + 1) * width)
            moves = ByteArray((rows + 1) * width)
        }
        costs[0] = 0.0
        for (i in 1..rows) {
            costs[i * width] = costs[(i - 1) * width] + extraCost(start + i - 1)
            moves[i * width] = EXTRA
        }
        for (j in 1..columns) {
            costs[j] = costs[j - 1] + missing(meant, start + j - 1).cost
            moves[j] = MISSING
        }
        for (i in 1..rows) {
            for (j in 1..columns) {
                val here = i * width + j
                val t = start + i - 1
                val c = start + j - 1
                var best = costs[here - width - 1] + if (typed[t] == meant[c]) 0.0 else replacementCost(t, meant[c])
                var move = LETTER
                val withExtra = costs[here - width] + extraCost(t)
                if (withExtra < best) {
                    best = withExtra
                    move = EXTRA
                }
                val withMissing = costs[here - 1] + missing(meant, c).cost
                if (withMissing < best) {
                    best = withMissing
                    move = MISSING
                }
                if (i > 1 && j > 1 && typed[t] == meant[c - 1] && typed[t - 1] == meant[c] &&
                    typed[t] != typed[t - 1] && !chosen[t] && !chosen[t - 1]
                ) {
                    val withSwap = costs[here - 2 * width - 2] + SLIP
                    if (withSwap < best) {
                        best = withSwap
                        move = SWAP
                    }
                }
                costs[here] = best
                moves[here] = move
            }
        }
    }

    /** Walks the cheapest way back and counts what happened on it. */
    private fun count(meant: String, start: Int, rows: Int, columns: Int): Slips {
        var misHit = 0
        var tapCost = 0.0
        val counts = IntArray(Kind.entries.size)
        var i = rows
        var j = columns
        while (i > 0 || j > 0) {
            val t = start + i - 1
            val c = start + j - 1
            when (moves[i * (columns + 1) + j]) {
                LETTER -> {
                    if (typed[t] != meant[c]) {
                        val kind = replacement(t, meant[c])
                        if (kind == null) {
                            misHit++
                            tapCost += tapCostOf(t, meant[c])
                        } else {
                            counts[kind.ordinal]++
                        }
                    }
                    i--
                    j--
                }
                EXTRA -> {
                    counts[extra(t).ordinal]++
                    i--
                }
                MISSING -> {
                    counts[missing(meant, c).ordinal]++
                    j--
                }
                SWAP -> {
                    counts[Kind.SWAPPED.ordinal]++
                    i -= 2
                    j -= 2
                }
            }
        }
        return Slips(
            misHit = misHit,
            tapCost = tapCost,
            misspelt = counts[Kind.MISSPELT.ordinal],
            farOff = counts[Kind.FAR_OFF.ordinal],
            leftSingle = counts[Kind.LEFT_SINGLE.ordinal],
            leftOut = counts[Kind.LEFT_OUT.ordinal],
            unmarked = counts[Kind.UNMARKED.ordinal],
            typedTwice = counts[Kind.TYPED_TWICE.ordinal],
            strayBeside = counts[Kind.STRAY_BESIDE.ordinal],
            stray = counts[Kind.STRAY.ordinal],
            swapped = counts[Kind.SWAPPED.ordinal],
            tapsAgree = taps != null && misHit > 0 && counts.sum() == 0 &&
                tapCost * 2 * TouchScoring.TOUCH_SIGMA2 <= TAPS_AGREE * typed.length,
        )
    }

    /** The kinds of slip but the tap that missed its key, with the [Slips.cost] of each. */
    private enum class Kind(val cost: Double) {
        MISSPELT(SLIP),
        FAR_OFF(FAR),
        LEFT_SINGLE(DOUBLED),
        LEFT_OUT(SLIP),
        UNMARKED(MARK),
        TYPED_TWICE(DOUBLED),
        STRAY_BESIDE(SLIP),
        STRAY(FAR),
        SWAPPED(SLIP),
    }

    /** The letter typed at [at] is one too many. */
    private fun extra(at: Int): Kind {
        val letter = typed[at]
        val before = typed.getOrNull(at - 1)
        val after = typed.getOrNull(at + 1)
        return when {
            letter == before || letter == after -> Kind.TYPED_TWICE
            before != null && areNear(before, letter) || after != null && areNear(after, letter) -> Kind.STRAY_BESIDE
            else -> Kind.STRAY
        }
    }

    private fun extraCost(at: Int): Double = if (chosen[at]) Double.POSITIVE_INFINITY else extra(at).cost

    /** The letter of [meant] at [at] was left out. */
    private fun missing(meant: String, at: Int): Kind {
        val letter = meant[at]
        return when {
            letter == '\'' || letter == '’' -> Kind.UNMARKED
            letter == meant.getOrNull(at - 1) || letter == meant.getOrNull(at + 1) -> Kind.LEFT_SINGLE
            else -> Kind.LEFT_OUT
        }
    }

    /** What the letter typed at [at] in place of [meant] is a slip of, or null for a tap that missed its key. */
    private fun replacement(at: Int, meant: Char): Kind? = when {
        isAccentOf(typed[at], meant) -> Kind.UNMARKED
        tapCostOf(at, meant) < MIS_HIT_LIMIT -> null
        else -> spelledFor(typed[at], meant)
    }

    private fun replacementCost(at: Int, meant: Char): Double {
        if (chosen[at]) return Double.POSITIVE_INFINITY
        if (isAccentOf(typed[at], meant)) return Kind.UNMARKED.cost
        return minOf(spelledFor(typed[at], meant).cost, tapCostOf(at, meant))
    }

    /** [letter] typed for [meant] with no help from the tap. */
    private fun spelledFor(letter: Char, meant: Char): Kind = when {
        areNear(letter, meant) -> Kind.MISSPELT
        letter in CorrectionReaders.VOWELS && meant in CorrectionReaders.VOWELS -> Kind.MISSPELT
        else -> Kind.FAR_OFF
    }

    /** What the tap at [at] says against [meant]; without one, what the distance between the two keys does. */
    private fun tapCostOf(at: Int, meant: Char): Double {
        val key = if (nearest[at].isNaN()) -1 else layout!!.indexOf(meant)
        if (key < 0) return if (areNear(typed[at], meant)) SLIP else FAR
        val excess = layout!!.sqDistance(key, taps!![2 * at], taps[2 * at + 1]) - nearest[at]
        return excess / (2 * TouchScoring.TOUCH_SIGMA2)
    }

    private fun areNear(a: Char, b: Char): Boolean =
        (sqDistance(a, b) ?: Float.MAX_VALUE) <= CorrectionReaders.NEAR_KEY_SQ

    /** Whether one of the two is the other with an accent: `n` and `ñ`. */
    private fun isAccentOf(a: Char, b: Char): Boolean =
        (a.code >= 0x80 || b.code >= 0x80) && DictFold.foldAccents(a.toString()) == DictFold.foldAccents(b.toString())

    companion object {
        /** The nats from which on a tap says that the letter typed was the letter aimed at. */
        const val MIS_HIT_LIMIT = 4.5

        /**
         * How far a word's taps may miss the meant keys, squared, in key widths and per letter, and still agree with
         * them.
         */
        private const val TAPS_AGREE = 0.1

        private const val SLIP = 2.5
        private const val DOUBLED = 1.5
        private const val FAR = 5.0
        private const val MARK = 0.5
        private const val CUT_SHORT = 1.5

        private const val LETTER: Byte = 0
        private const val EXTRA: Byte = 1
        private const val MISSING: Byte = 2
        private const val SWAP: Byte = 3
    }
}
