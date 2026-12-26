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
 * Decodes what the user *meant* directly from where their fingers landed (issue #242).
 *
 * The classic corrector takes the already-resolved string ("hte") and looks for dictionary words within one
 * edit. That throws away the only evidence that matters — how close each tap was to its key — and it can
 * only ever propose words reachable by a single edit. Measured on the shipping dictionary, the intended word
 * is inside that candidate set just **52.7 %** of the time; a beam search over the taps finds it **99.7 %**
 * of the time, which is where nearly all of the accuracy difference to a commercial keyboard comes from.
 *
 * The search walks the taps left to right. At each tap it considers only the [KEY_ALTERNATIVES] nearest
 * keys, keeps the [BEAM_WIDTH] cheapest paths, and immediately discards any path that is no longer the
 * prefix of a real word. Cost per key is the *excess* squared distance over the closest key, so a
 * dead-centre tap is free and only genuine ambiguity is paid for — that keeps the numbers on the same scale
 * as the legacy proximity model instead of drowning the language model.
 *
 * Pruning uses [PrefixIndex], a plain sorted word list: a path is a range `[lo, hi)` of dictionary entries
 * sharing that prefix. A binary search narrows it to the next letter. For common starts the index keeps
 * the bounds of each next letter ready. Neither path needs strings in the loop.
 */
object TouchBeamDecoder {

    /** How many paths survive each tap. 24 was ample in simulation; wider changed nothing measurable. */
    private const val BEAM_WIDTH = 24

    /** Keys considered per tap. Beyond ~6 the extra keys are too far away to ever win. */
    private const val KEY_ALTERNATIVES = 6

    /** Longest word to decode. Guards the (linear) cost on pathological input. */
    private const val MAX_LENGTH = 32

    /** A decoded word together with the total excess tap distance that produced it (lower is better). */
    class Candidate(val word: String, val cost: Float)

    /**
     * A reading of the taps as the *start* of a word: every dictionary entry in `[lo, hi)` of the index
     * begins with the same `taps`-long prefix, and [cost] is what reading the taps that way cost.
     */
    class PrefixReading(val lo: Int, val hi: Int, val cost: Float)

    /**
     * Lexicographically sorted lowercase dictionary, supporting prefix queries as range narrowing.
     * Built once per language and cached alongside the other per-language data.
     *
     * [freqs], when given, holds each word's dictionary frequency at the same position, so a range can be
     * searched for its most frequent words without a map lookup per entry (issue #381).
     */
    class PrefixIndex internal constructor(val words: WordList, val freqs: IntArray, counted: LetterModel? = null) {
        constructor(words: Array<String>, freqs: IntArray = IntArray(0)) : this(StringWordList(words), freqs)

        /**
         * How well letters follow each other in these words. Where that was not counted beforehand, it is when first
         * asked for: only English asks.
         */
        internal val letters: LetterModel by lazy {
            counted ?: LetterModel((0 until words.size).asSequence().map(words::wordAt).asIterable())
        }

        // A two-edit search revisits nearly every two-letter prefix. Keep the next letters and their
        // bounds for the large ranges near the start. Deeper and smaller ranges stay cheap to search.
        private class Branch(val lo: Int, val hi: Int, val letters: CharArray, val bounds: IntArray) {
            fun range(ch: Char): Long {
                val i = letters.binarySearch(ch)
                if (i < 0) return -1L
                return (bounds[i].toLong() shl 32) or bounds[i + 1].toLong()
            }
        }

        private val branches = buildBranches()

        private fun buildBranches(): Array<Array<Branch?>> {
            // At one depth the ranges are disjoint. Two this wide cannot start in the same block.
            val levels = Array(3) { arrayOfNulls<Branch>(words.size / MIN_WORDS + 1) }
            var letters = CharArray(32)
            var bounds = IntArray(letters.size + 1)
            fun save(lo: Int, hi: Int, depth: Int) {
                if (depth >= levels.size || hi - lo < MIN_WORDS) return
                var count = 0
                scanChildren(lo, hi, depth) { ch, first, _ ->
                    if (count == letters.size) {
                        letters = letters.copyOf(count * 2)
                        bounds = bounds.copyOf(count * 2 + 1)
                    }
                    letters[count] = ch
                    bounds[count++] = first
                }
                bounds[count] = hi
                val branch = Branch(lo, hi, letters.copyOf(count), bounds.copyOf(count + 1))
                levels[depth][lo / MIN_WORDS] = branch
                if (depth + 1 < levels.size) {
                    for (i in branch.letters.indices) save(branch.bounds[i], branch.bounds[i + 1], depth + 1)
                }
            }
            save(0, words.size, 0)
            return levels
        }

        private fun branch(lo: Int, hi: Int, depth: Int): Branch? {
            if (depth >= branches.size || hi - lo < MIN_WORDS) return null
            return branches[depth][lo / MIN_WORDS]?.takeIf { it.lo == lo && it.hi == hi }
        }

        /**
         * Narrows `[lo, hi)` — all words sharing a prefix of length [depth] — to those whose character at
         * [depth] equals [ch]. Returns the packed range `(lo shl 32) or hi`, or -1 when nothing matches.
         *
         * Words shorter than `depth + 1` sort before all longer ones inside the range, so the matching
         * entries are always contiguous and binary search applies.
         */
        fun narrow(lo: Int, hi: Int, depth: Int, ch: Char): Long {
            branch(lo, hi, depth)?.let { return it.range(ch) }
            val start = lowerBound(lo, hi, depth, ch)
            if (start >= hi) return -1L
            if (keyAt(start, depth) != ch.code) return -1L
            val end = upperBound(start, hi, depth, ch)
            return (start.toLong() shl 32) or (end.toLong() and 0xFFFFFFFFL)
        }

        /** The packed range of every word starting with [prefix], or -1 when none does. */
        fun rangeOf(prefix: String): Long = extend(0, words.size, 0, prefix, 0)

        /**
         * Whether a word goes on with another letter where [prefix] ends. The possessive and the contractions of
         * [prefix] itself do not count: an apostrophe sorts before every letter, so the last word tells.
         */
        fun anyLongerThan(prefix: String): Boolean {
            val range = rangeOf(prefix)
            return range >= 0 && keyAt((range and 0xFFFFFFFFL).toInt() - 1, prefix.length) > '\''.code
        }

        /**
         * Narrows `[lo, hi)` — words sharing a prefix of length [depth] — by the characters of [s] from
         * index [from] on, one per depth. Returns the packed range, or -1 as soon as nothing matches.
         */
        fun extend(lo: Int, hi: Int, depth: Int, s: String, from: Int): Long {
            var a = lo
            var b = hi
            var d = depth
            for (j in from until s.length) {
                val packed = narrow(a, b, d, s[j])
                if (packed < 0) return -1L
                a = (packed ushr 32).toInt()
                b = (packed and 0xFFFFFFFFL).toInt()
                d++
            }
            return (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)
        }

        /**
         * The entry of a packed range that is exactly [length] characters long, or null. Within a range of
         * words sharing a prefix of that length, it is the one that sorts first.
         */
        fun exactWord(packed: Long, length: Int): String? {
            if (packed < 0) return null
            val first = (packed ushr 32).toInt()
            return if (words.lengthOf(first) == length) words.wordAt(first) else null
        }

        // Keep these three arguments unboxed on every step of the search.
        internal fun interface Child {
            fun visit(ch: Char, lo: Int, hi: Int)
        }

        /**
         * Calls [action] once per character occurring at position [depth] in `[lo, hi)` — words sharing a
         * prefix of length [depth] — with the sub-range of entries that have it there. The entry that ends
         * at [depth], if there is one, sorts first and has no such character.
         */
        internal fun forEachChild(lo: Int, hi: Int, depth: Int, action: Child) {
            val branch = branch(lo, hi, depth) ?: return scanChildren(lo, hi, depth, action)
            for (i in branch.letters.indices) action.visit(branch.letters[i], branch.bounds[i], branch.bounds[i + 1])
        }

        private fun scanChildren(lo: Int, hi: Int, depth: Int, action: Child) {
            var p = lo
            while (p < hi && words.lengthOf(p) <= depth) p++
            while (p < hi) {
                val ch = words.charAt(p, depth)
                val end = upperBound(p, hi, depth, ch)
                action.visit(ch, p, end)
                p = end
            }
        }

        /** The letter of word [index] at [depth], or -1, which sorts before every letter, where the word has ended. */
        private fun keyAt(index: Int, depth: Int): Int =
            if (words.lengthOf(index) <= depth) -1 else words.charAt(index, depth).code

        private fun lowerBound(lo: Int, hi: Int, depth: Int, ch: Char): Int {
            var a = lo
            var b = hi
            val target = ch.code
            while (a < b) {
                val mid = (a + b) ushr 1
                if (keyAt(mid, depth) < target) a = mid + 1 else b = mid
            }
            return a
        }

        private fun upperBound(lo: Int, hi: Int, depth: Int, ch: Char): Int {
            var a = lo
            var b = hi
            val target = ch.code
            while (a < b) {
                val mid = (a + b) ushr 1
                if (keyAt(mid, depth) <= target) a = mid + 1 else b = mid
            }
            return a
        }

        private companion object {
            const val MIN_WORDS = 32
        }
    }

    /**
     * Decodes [points] (a flat `[x0, y0, x1, y1, …]` in key-width units, NaN marking a character the user
     * chose deliberately) into the most plausible complete dictionary words of the same length.
     *
     * [typed] is what the keyboard resolved the taps to; it is only consulted for the NaN positions, whose
     * character is treated as certain. Returns at most [maxResults] candidates, cheapest first.
     */
    fun decode(
        points: FloatArray,
        typed: String,
        index: PrefixIndex,
        layout: KeyProximityInfo.Layout,
        maxResults: Int,
    ): List<Candidate> {
        val beam = search(points, typed, index, layout) ?: return emptyList()
        val length = points.size / 2
        // A surviving range starts with the word that is exactly `length` characters long, if one exists —
        // shorter-or-equal entries sort first among words sharing the prefix.
        val out = ArrayList<Candidate>(minOf(beam.size, maxResults))
        for (reading in beam) {
            if (index.words.lengthOf(reading.lo) == length) {
                out.add(Candidate(index.words.wordAt(reading.lo), reading.cost))
            }
            if (out.size >= maxResults) break
        }
        return out
    }

    /**
     * Decodes [points] into the plausible *beginnings* of words — every prefix the beam still holds after
     * the last tap, cheapest first (issue #381). [decode] keeps only the ones that are a whole word by
     * themselves; this is what a half-typed word with a slip in it needs, since the word it belongs to is
     * longer than what has been typed.
     */
    fun decodePrefixes(
        points: FloatArray,
        typed: String,
        index: PrefixIndex,
        layout: KeyProximityInfo.Layout,
    ): List<PrefixReading> = search(points, typed, index, layout).orEmpty()

    /** The beam itself: the surviving prefix readings after the last tap, cheapest first, or null. */
    private fun search(
        points: FloatArray,
        typed: String,
        index: PrefixIndex,
        layout: KeyProximityInfo.Layout,
    ): List<PrefixReading>? {
        val length = points.size / 2
        if (length == 0 || length > MAX_LENGTH || typed.length != length || index.words.isEmpty()) {
            return null
        }

        // Beam state, kept in parallel primitive arrays: dictionary range plus accumulated cost.
        var los = IntArray(1)
        var his = IntArray(1) { index.words.size }
        var costs = FloatArray(1)
        var count = 1

        val alternatives = IntArray(KEY_ALTERNATIVES)
        val nextLos = IntArray(BEAM_WIDTH * KEY_ALTERNATIVES)
        val nextHis = IntArray(BEAM_WIDTH * KEY_ALTERNATIVES)
        val nextCosts = FloatArray(BEAM_WIDTH * KEY_ALTERNATIVES)

        for (depth in 0 until length) {
            val x = points[depth * 2]
            val y = points[depth * 2 + 1]
            val isExact = x.isNaN() || y.isNaN()
            val nearest = if (isExact) 0f else layout.nearestSqDistance(x, y)
            val altCount = if (isExact) 0 else layout.nearestKeys(x, y, alternatives)
            var produced = 0

            for (s in 0 until count) {
                if (isExact) {
                    // A deliberately chosen character: no neighbours, no cost.
                    val packed = index.narrow(los[s], his[s], depth, typed[depth].lowercaseChar())
                    if (packed >= 0) {
                        nextLos[produced] = (packed ushr 32).toInt()
                        nextHis[produced] = (packed and 0xFFFFFFFFL).toInt()
                        nextCosts[produced] = costs[s]
                        produced++
                    }
                    continue
                }
                for (a in 0 until altCount) {
                    val keyIndex = alternatives[a]
                    val ch = layout.codeAt(keyIndex).toChar().lowercaseChar()
                    val packed = index.narrow(los[s], his[s], depth, ch)
                    if (packed < 0) continue
                    nextLos[produced] = (packed ushr 32).toInt()
                    nextHis[produced] = (packed and 0xFFFFFFFFL).toInt()
                    nextCosts[produced] = costs[s] + (layout.sqDistance(keyIndex, x, y) - nearest)
                    produced++
                }
            }

            if (produced == 0) return null

            // Keep the cheapest BEAM_WIDTH paths. A partial selection sort is fine at this size and avoids
            // allocating boxed comparators on a per-keystroke path.
            val keep = minOf(produced, BEAM_WIDTH)
            for (i in 0 until keep) {
                var best = i
                for (j in i + 1 until produced) if (nextCosts[j] < nextCosts[best]) best = j
                if (best != i) {
                    val tl = nextLos[i]; nextLos[i] = nextLos[best]; nextLos[best] = tl
                    val th = nextHis[i]; nextHis[i] = nextHis[best]; nextHis[best] = th
                    val tc = nextCosts[i]; nextCosts[i] = nextCosts[best]; nextCosts[best] = tc
                }
            }
            if (los.size < keep) {
                los = IntArray(keep); his = IntArray(keep); costs = FloatArray(keep)
            }
            for (i in 0 until keep) {
                los[i] = nextLos[i]; his[i] = nextHis[i]; costs[i] = nextCosts[i]
            }
            count = keep
        }

        // The selection sort above leaves the survivors cheapest first.
        return List(count) { s -> PrefixReading(los[s], his[s], costs[s]) }
    }
}
