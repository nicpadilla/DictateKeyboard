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

import dev.patrickgold.florisboard.ime.keyboard.KeyData
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import kotlin.math.abs

/**
 * Live snapshot of the character keyboard's key geometry, for the autocorrect touch model (issue #242).
 * Updated from the rendered layout every time the CHARACTERS keyboard is shown — independent of glide
 * typing (the layout normally only feeds the glide classifier, which is off for many users).
 *
 * All coordinates are stored **normalized to key widths**, so everything downstream is resolution- and
 * DPI-independent: a distance of 1.0 means "one key width apart".
 *
 * Two consumers, deliberately different in what they know:
 *  - [normSqDistance] compares two *keys* and serves the legacy edit-distance ranking, which only ever sees
 *    the resolved character, not where the finger actually landed.
 *  - [snapshot] hands the beam decoder an immutable [Layout] so one decode sees one consistent geometry
 *    even if the keyboard re-lays-out underneath it.
 */
object KeyProximityInfo {

    /**
     * Immutable view of one keyboard layout, in key-width units. Primitive arrays throughout: this is a
     * per-keystroke hot path and the decoder queries it thousands of times per word.
     *
     * A data class, so that one layout is built from another with [copy]: every field it does not change, whoever
     * added it, comes along. Its equality is the arrays' identity, and nothing compares layouts anyway.
     */
    data class Layout(
        private val codes: IntArray,
        private val xs: FloatArray,
        private val ys: FloatArray,
        /** How many dp one unit is wide, which says how large the keys are to a finger, or 0 where it is not known. */
        val unitDp: Float = 0f,
        // What [heldUpright] measures by: how many times as far a tap's squared distance counts, and that of two rows.
        private val tapStretch: Float = 1f,
        private val rowStretch: Float = 1f,
        /**
         * The visible box of each space bar, in the same units, as left, top, right and bottom: none for a layout
         * without one, two for a split layout (keyboards project, phase 7). Last and named wherever it is passed, so
         * that a parameter added before it cannot take its place.
         */
        private val spaceBars: List<FloatArray> = emptyList(),
    ) {
        val size: Int get() = codes.size

        /** Where each space bar reaches, as left, top, right and bottom, for the phone trial's typing log. */
        internal val spaceBarBoxes: List<FloatArray> get() = spaceBars

        /**
         * From the middle of one letter to the middle of the next, across and down, in the same units: a tenth more
         * than a key is wide, for the gap between two.
         */
        val pitchX: Float get() = pitches.first
        val pitchY: Float get() = pitches.second

        private val pitches: Pair<Float, Float> by lazy {
            val rows = ArrayList<MutableList<Int>>()
            for (i in codes.indices.filter { Character.isLetter(codes[it]) }.sortedBy { ys[it] }) {
                val row = rows.lastOrNull()?.takeIf { abs(ys[i] - ys[it.first()]) < SAME_ROW }
                row?.add(i) ?: rows.add(mutableListOf(i))
            }
            val across = usual(rows.flatMap { row -> row.map { xs[it] }.sorted().zipWithNext { a, b -> b - a } }) ?: 1f
            across to (usual(rows.map { ys[it.first()] }.zipWithNext { a, b -> b - a }) ?: across)
        }

        /** The one in the middle, so that a gap between two halves or a hint key does not count. */
        private fun usual(gaps: List<Float>): Float? =
            gaps.filter { it > 0f }.sorted().let { it.getOrNull(it.size / 2) }

        /**
         * How many times as wide as on a phone held upright the keys are: about 2 held sideways or on a tablet, and 1
         * on every phone held upright, or where [unitDp] is not known. The width in dp says it, for a finger is as
         * large on either. The shape of a key does not: the user may make an upright keyboard low as well.
         */
        val timesUpright: Float by lazy {
            val pitch = pitchX * unitDp
            if (pitch <= WIDEST_UPRIGHT_DP) 1f else pitch / UPRIGHT_DP
        }

        /**
         * This layout with its distances measured as on a phone held upright, which is what the weights of the English
         * corrector are made for ([SlipEvidence]); the layout itself where it is one.
         *
         * Held sideways, or on a tablet, the keys are twice as wide and their rows hardly farther apart. There the rows
         * count as far apart as they would be beside such keys, or `q` and `z` were neighbours. And a tap counts as
         * farther off, by the square root of [timesUpright]. A finger scatters no more on wide keys, which would make
         * it the whole of that, but what hits the wrong one of them is most often a tap gone far astray.
         */
        val heldUpright: Layout by lazy {
            if (timesUpright == 1f) return@lazy this
            copy(tapStretch = timesUpright, rowStretch = maxOf(1f, UPRIGHT_ROWS * pitchX / pitchY))
        }

        /**
         * The letters whose keys sit right above a space bar: in the row of letters closest above it, with their
         * centre over its width (keyboards project, phase 7). A thumb that comes down a little high on the space bar
         * types one of these instead, as `thisbis` for "this is". `c`, `v`, `b` and `n` on Dictate's QWERTY, where `x`
         * and `m` stand over the emoji key and the full stop. Empty without a space bar.
         */
        val besideSpaceBar: Set<Char> by lazy {
            val out = HashSet<Char>()
            for (bar in spaceBars) {
                val left = bar[0]
                val top = bar[1]
                val right = bar[2]
                var row = Float.NEGATIVE_INFINITY
                for (i in codes.indices) if (Character.isLetter(codes[i]) && ys[i] < top && ys[i] > row) row = ys[i]
                codes.indices
                    .filter { Character.isLetter(codes[it]) && abs(ys[it] - row) < SAME_ROW && xs[it] in left..right }
                    .mapTo(out) { codes[it].toChar().lowercaseChar() }
            }
            out
        }

        /**
         * The letters whose keys lie against Shift: the first ones of the two lowest rows of letters, `a` and `z` on
         * QWERTY. A tap meant for one of them that lands on Shift types nothing and makes the next letter a capital.
         */
        val besideShift: Set<Char> by lazy {
            val letters = codes.indices.filter { Character.isLetter(codes[it]) }
            fun firstOf(row: Float) = letters.filter { abs(ys[it] - row) < SAME_ROW }.minByOrNull { xs[it] }
            val lowest = letters.maxOfOrNull { ys[it] } ?: return@lazy emptySet()
            val above = letters.map { ys[it] }.filter { it < lowest - SAME_ROW }.maxOrNull()
            listOfNotNull(firstOf(lowest), above?.let(::firstOf)).mapTo(HashSet()) {
                codes[it].toChar().lowercaseChar()
            }
        }

        /**
         * How far up from the space bar to the key of [letter] right above it ([besideSpaceBar]) a tap at [y] lies: 0
         * half way between the middles of the two, 1 in the middle of the letter. In rows, whatever the shape of the
         * keys. Null for a letter that sits elsewhere.
         */
        fun heightAboveSpaceBar(letter: Char, y: Float): Float? {
            if (letter.lowercaseChar() !in besideSpaceBar) return null
            val key = indexOf(letter)
            val bar = spaceBars.firstOrNull { xs[key] in it[0]..it[2] } ?: return null
            val row = (bar[1] + bar[3]) / 2 - ys[key]
            return 2 * (ys[key] - y) / row + 1
        }

        fun codeAt(index: Int): Int = codes[index]

        /** The centre of the key at [index], in key-width units. */
        fun centreX(index: Int): Float = xs[index]

        fun centreY(index: Int): Float = ys[index]

        /** Squared distance from the normalized point ([x], [y]) to the centre of the key at [index], in key-width². */
        fun sqDistance(index: Int, x: Float, y: Float): Float {
            val dx = xs[index] - x
            val dy = ys[index] - y
            return (dx * dx + dy * dy) * tapStretch
        }

        /** Squared distance between the centres of two keys of this layout, in key-width². */
        fun sqDistanceBetween(a: Int, b: Int): Float {
            val dx = xs[a] - xs[b]
            val dy = (ys[a] - ys[b]) * rowStretch
            return dx * dx + dy * dy
        }

        /** The same for the keys of two letters, or null where one of them has none. */
        fun sqDistanceBetween(a: Char, b: Char): Float? {
            if (a in 'a'..'z' && b in 'a'..'z') return sqBetweenLetters[(a - 'a') * LETTERS + (b - 'a')]
            return measured(a, b)
        }

        /** That of every two letters from a to z. As objects: a word asks thousands of times, and each would be new. */
        private val sqBetweenLetters: Array<Float?> by lazy {
            Array(LETTERS * LETTERS) { measured('a' + it / LETTERS, 'a' + it % LETTERS) }
        }

        private fun measured(a: Char, b: Char): Float? {
            if (a == b) return 0f
            val ia = indexOf(a)
            if (ia < 0) return null
            val ib = indexOf(b)
            if (ib < 0) return null
            return sqDistanceBetween(ia, ib)
        }

        /** Squared distance to the closest key of all — the reference cost for a likelihood ratio. */
        fun nearestSqDistance(x: Float, y: Float): Float {
            var best = Float.MAX_VALUE
            for (i in codes.indices) {
                val d = sqDistance(i, x, y)
                if (d < best) best = d
            }
            return if (best == Float.MAX_VALUE) 0f else best
        }

        /**
         * Writes the indices of the [out].size keys closest to ([x], [y]) into [out], nearest first, and
         * returns how many were written. Insertion into a tiny fixed array — with ~30 keys and a handful of
         * slots this beats allocating and sorting a list on every tap of every beam expansion.
         */
        fun nearestKeys(x: Float, y: Float, out: IntArray): Int {
            val want = minOf(out.size, codes.size)
            if (want == 0) return 0
            val dists = FloatArray(want) { Float.MAX_VALUE }
            var filled = 0
            for (i in codes.indices) {
                val d = sqDistance(i, x, y)
                if (filled < want || d < dists[want - 1]) {
                    var pos = if (filled < want) filled else want - 1
                    while (pos > 0 && dists[pos - 1] > d) {
                        dists[pos] = dists[pos - 1]
                        out[pos] = out[pos - 1]
                        pos--
                    }
                    dists[pos] = d
                    out[pos] = i
                    if (filled < want) filled++
                }
            }
            return filled
        }

        /** Index of the key for [char], or -1 — tries the exact code first, then the lowercase one. */
        fun indexOf(char: Char): Int {
            val code = char.code
            for (i in codes.indices) if (codes[i] == code) return i
            val lower = char.lowercaseChar().code
            if (lower != code) {
                for (i in codes.indices) if (codes[i] == lower) return i
            }
            return -1
        }
    }

    /** The letters from a to z. */
    private const val LETTERS = 26

    /** How far apart two key centres may lie, in key widths, and still count as one row. */
    private const val SAME_ROW = 0.25f

    /**
     * From the middle of one key to the middle of the next on a phone held upright, in dp: ten keys across the screen
     * of the one the weights of the English corrector were made for, and across the widest there are
     * ([Layout.timesUpright]).
     */
    private const val UPRIGHT_DP = 39.1f
    private const val WIDEST_UPRIGHT_DP = 45f

    /** How far apart its rows of letters are, in key pitches ([Layout.heldUpright]). */
    private const val UPRIGHT_ROWS = 1.45f

    @Volatile
    private var layout: Layout? = null

    // Pixel width of one key in the currently rendered layout, for converting raw touch coordinates.
    @Volatile
    private var keyWidthPx: Float = 0f

    /**
     * Update from the currently rendered character keys. Cheap; called on each layout of the letters view. [density] is
     * how many pixels a dp has, or 0 where it is not known.
     */
    fun update(keys: List<TextKey>, density: Float = 0f) {
        if (keys.isEmpty()) return
        var width = 0f
        for (k in keys) {
            val code = (k.data as? KeyData)?.code ?: continue
            if (code < 32) continue
            val w = k.visibleBounds.width
            if (w > 0f) {
                width = w
                break
            }
        }
        if (width <= 0f) return
        val codes = ArrayList<Int>(keys.size)
        val xs = ArrayList<Float>(keys.size)
        val ys = ArrayList<Float>(keys.size)
        val spaceBars = ArrayList<FloatArray>(1)
        for (k in keys) {
            val code = (k.data as? KeyData)?.code ?: continue
            if (code < 32) continue // skip control/action keys (space, shift, delete, …)
            val bounds = k.visibleBounds
            codes.add(code)
            xs.add(bounds.center.x / width)
            ys.add(bounds.center.y / width)
            // v3 (phase 7): where each space bar reaches, for the letters a thumb types in its place; a split layout
            // has two.
            if (code == KeyCode.SPACE) {
                spaceBars.add(
                    floatArrayOf(bounds.left / width, bounds.top / width, bounds.right / width, bounds.bottom / width),
                )
            }
        }
        if (codes.isEmpty()) return
        keyWidthPx = width
        layout = Layout(
            codes.toIntArray(), xs.toFloatArray(), ys.toFloatArray(),
            unitDp = if (density > 0f) width / density else 0f, spaceBars = spaceBars,
        )
    }

    /**
     * Forgets the captured geometry, as before the first layout. For tests that capture a layout of their
     * own (keyboards project, phase 3a): this object outlives a test, and the next one must not inherit it.
     */
    internal fun reset() {
        layout = null
        keyWidthPx = 0f
    }

    /**
     * Takes [geometry], already in key-width units, as if a keyboard of keys one pixel wide had been laid out: for
     * tests that need the neighbour rule without laying out a keyboard (keyboards project, phase 6). [reset] lets go
     * of it.
     */
    internal fun install(geometry: Layout) {
        layout = geometry
        keyWidthPx = 1f
    }

    /** True once a layout has been captured and distances can be computed. */
    val isReady: Boolean
        get() = layout != null && keyWidthPx > 0f

    /** Immutable geometry for one decode, or null if no layout has been rendered yet. */
    fun snapshot(): Layout? = layout

    /** Converts a raw touch coordinate in pixels to key-width units, or null if no layout is known. */
    fun normalize(xPx: Float, yPx: Float): FloatArray? {
        val w = keyWidthPx
        if (w <= 0f) return null
        return floatArrayOf(xPx / w, yPx / w)
    }

    /**
     * Squared physical distance between the keys for [a] and [b] in key-width² units (0 for the same char,
     * ~1 for horizontally adjacent keys). Returns null when either key is not in the current layout, so the
     * caller can fall back to a neutral cost.
     */
    fun normSqDistance(a: Char, b: Char): Float? = if (a == b) 0f else layout?.sqDistanceBetween(a, b)
}
