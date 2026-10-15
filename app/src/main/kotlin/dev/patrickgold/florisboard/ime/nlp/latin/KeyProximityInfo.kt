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
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey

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
     * A data class so that [aimedAt] is a [copy]: every field it does not change, whoever added it, comes along
     * (keyboards project, phase 8). Its equality is the arrays' identity, and nothing compares layouts anyway.
     */
    data class Layout(
        private val codes: IntArray,
        private val xs: FloatArray,
        private val ys: FloatArray,
        /**
         * Where taps on each key are expected to land, in the same units: its centre, unless this user's taps were
         * learned to land elsewhere (keyboards project, phase 8, [TapOffsets.applyTo]). Only the distance from a tap
         * to a key reads them; the distance between two keys stays the one between their centres.
         */
        private val aimXs: FloatArray = xs,
        private val aimYs: FloatArray = ys,
        /** The width of one unit in pixels, the key width everything is divided by, or 0 where it is not known. */
        val unitPx: Float = 0f,
        /** Whether the keyboard was laid out for a device held sideways (phase 8). */
        val landscape: Boolean = false,
        /**
         * Whether taps on these keys may teach where this user's fingers land (phase 8): not on a floating keyboard,
         * nor on one split in two halves.
         */
        val adaptable: Boolean = true,
    ) {
        val size: Int get() = codes.size

        fun codeAt(index: Int): Int = codes[index]

        /** The centre of the key at [index], in key-width units (phase 8). */
        fun centreX(index: Int): Float = xs[index]

        fun centreY(index: Int): Float = ys[index]

        /**
         * This layout with the taps on each key expected at [aimXs], [aimYs] rather than at its centre (phase 8), and
         * every other field as it is.
         */
        fun aimedAt(aimXs: FloatArray, aimYs: FloatArray): Layout = copy(aimXs = aimXs, aimYs = aimYs)

        /**
         * Squared distance from the normalized point ([x], [y]) to the key at [index], in key-width²: to where taps on
         * it are expected, its centre unless learned otherwise (phase 8).
         */
        fun sqDistance(index: Int, x: Float, y: Float): Float {
            val dx = aimXs[index] - x
            val dy = aimYs[index] - y
            return dx * dx + dy * dy
        }

        /** Squared distance between the centres of two keys of this layout, in key-width². */
        fun sqDistanceBetween(a: Int, b: Int): Float {
            val dx = xs[a] - xs[b]
            val dy = ys[a] - ys[b]
            return dx * dx + dy * dy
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

    @Volatile
    private var layout: Layout? = null

    // Pixel width of one key in the currently rendered layout, for converting raw touch coordinates.
    @Volatile
    private var keyWidthPx: Float = 0f

    /**
     * Update from the currently rendered character keys. Cheap; called on each layout of the letters view. [landscape]
     * and [adaptable] say how the keyboard is shown, for the learned tap offsets (keyboards project, phase 8): which
     * way the device is held, and whether taps on these keys may teach them.
     */
    fun update(keys: List<TextKey>, landscape: Boolean = false, adaptable: Boolean = true) {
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
        for (k in keys) {
            val code = (k.data as? KeyData)?.code ?: continue
            if (code < 32) continue // skip control/action keys (space, shift, delete, …)
            val bounds = k.visibleBounds
            codes.add(code)
            xs.add(bounds.center.x / width)
            ys.add(bounds.center.y / width)
        }
        if (codes.isEmpty()) return
        keyWidthPx = width
        layout = Layout(
            codes.toIntArray(), xs.toFloatArray(), ys.toFloatArray(),
            unitPx = width, landscape = landscape, adaptable = adaptable,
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
