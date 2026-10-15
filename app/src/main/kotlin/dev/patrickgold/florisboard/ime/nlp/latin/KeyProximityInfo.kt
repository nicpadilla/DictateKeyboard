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
     */
    class Layout(
        private val codes: IntArray,
        private val xs: FloatArray,
        private val ys: FloatArray,
        /**
         * The visible box of each space bar, in the same units, as left, top, right and bottom: none for a layout
         * without one, two for a split layout (keyboards project, phase 7). Last and named wherever it is passed, so
         * that a parameter added before it cannot take its place.
         */
        private val spaceBars: List<FloatArray> = emptyList(),
    ) {
        val size: Int get() = codes.size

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
         * This layout with any of its parts replaced, and everything else, its space bars included, kept: the way to
         * build one layout from another (keyboards project, phase 7).
         */
        fun copy(
            codes: IntArray = this.codes,
            xs: FloatArray = this.xs,
            ys: FloatArray = this.ys,
            spaceBars: List<FloatArray> = this.spaceBars,
        ): Layout = Layout(codes, xs, ys, spaceBars = spaceBars)

        fun codeAt(index: Int): Int = codes[index]

        /** Squared distance from the normalized point ([x], [y]) to the key at [index], in key-width². */
        fun sqDistance(index: Int, x: Float, y: Float): Float {
            val dx = xs[index] - x
            val dy = ys[index] - y
            return dx * dx + dy * dy
        }

        /** Squared distance between two keys of this layout, in key-width². */
        fun sqDistanceBetween(a: Int, b: Int): Float = sqDistance(a, xs[b], ys[b])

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

    /** How far apart two key centres may lie, in key widths, and still count as one row ([Layout.besideSpaceBar]). */
    private const val SAME_ROW = 0.25f

    @Volatile
    private var layout: Layout? = null

    // Pixel width of one key in the currently rendered layout, for converting raw touch coordinates.
    @Volatile
    private var keyWidthPx: Float = 0f

    /** Update from the currently rendered character keys. Cheap; called on each layout of the letters view. */
    fun update(keys: List<TextKey>) {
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
        layout = Layout(codes.toIntArray(), xs.toFloatArray(), ys.toFloatArray(), spaceBars = spaceBars)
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
    fun normSqDistance(a: Char, b: Char): Float? {
        if (a == b) return 0f
        val l = layout ?: return null
        val ia = l.indexOf(a)
        if (ia < 0) return null
        val ib = l.indexOf(b)
        if (ib < 0) return null
        return l.sqDistanceBetween(ia, ib)
    }
}
