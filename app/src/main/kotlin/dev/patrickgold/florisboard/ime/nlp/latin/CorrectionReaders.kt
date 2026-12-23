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

import kotlin.math.ln

/**
 * The two ways a word the dictionary does not know is read back into words it does.
 *
 * - [byTouch] asks where the fingers were aiming: a beam over the taps (issue #242). It sees a finger
 *   that slid onto the next key better than anything else, and nothing else.
 * - [byEditDistance] asks which dictionary words the typed *string* almost is. It is blind to the taps,
 *   and so it is not fooled by them either.
 *
 * They fail on opposite inputs, which is the reason [merge] exists (issue #381). `helwo` meant as `hello`
 * has every tap on a neighbour of `growl`, so the beam reads `growl` and is done; the string is one
 * letter from `hello`, which only the edit-distance reader can see. For as long as a beam result
 * replaced the other reader outright, that word never reached the strip.
 *
 * Pure functions over plain maps, so the evaluation harness drives exactly what the keyboard runs —
 * the same reason [TouchScoring] is its own object.
 */
internal object CorrectionReaders {

    // Keyboard-proximity noisy-channel model of the edit-distance reader (Tier 1). Distances are in
    // key-width² units. Its own constants, kept apart from [TouchScoring], so the ranking without a trace
    // is bit-for-bit what it was before the touch path existed.
    private const val PROX_SIGMA2 = 1.0         // touch variance (~1 key-width std): near mis-taps cost little
    private const val NEUTRAL_SUB_SQDIST = 2.0  // fallback substitution distance² when key geometry is unknown
    private const val LENGTH_DIFF_PENALTY = -0.7 // flat log-penalty for insert/delete candidates
    private const val TRANSPOSE_PENALTY = -0.3   // adjacent-swap typo; cost independent of key distance

    /** Flat cost for a candidate of a different length (a dropped or doubled letter) on the touch path. */
    private const val TOUCH_LENGTH_PENALTY = -5.0

    /** How many words the beam returns before scoring. */
    const val BEAM_CANDIDATES = 12

    /** How many spelling fixes the strip offers for one word (issue #212). */
    const val MAX_CORRECTIONS = 3

    /** Longest word the distance-2 search runs for; it grows with the square of the length. */
    const val MAX_DISTANCE2_LEN = 12

    /**
     * Corrections decoded from tap positions, plus how well the taps actually support the best one.
     *
     * [topCost] is the winning candidate's excess tap distance, or null when it came from edit distance and
     * there is therefore no positional evidence either way (a dropped or doubled letter). [scores] holds
     * every candidate the reading weighed, not only the [words] it offers, on [TouchScoring]'s scale: what
     * the silent swap's confidence is measured against (keyboards project, phase 3).
     */
    class TouchReading(val words: List<String>, val topCost: Float?, val scores: Map<String, Double> = emptyMap())

    /**
     * Corrections decoded from where the fingers landed, as folded dictionary keys — or null when the beam
     * finds nothing at all.
     *
     * The beam contributes same-length candidates; a dropped or doubled letter changes the length and
     * cannot come out of it, so those still come from [EditDistance.edits1] and are scored with a flat
     * penalty. Both are then ranked on one scale: linear log-frequency prior, minus the excess tap
     * distance, plus the context bonus.
     */
    fun byTouch(
        points: FloatArray,
        typed: String,
        folded: String,
        freq: Map<String, Int>,
        alphabet: Set<Char>,
        prefixIndex: TouchBeamDecoder.PrefixIndex,
        layout: KeyProximityInfo.Layout,
        maxCount: Int,
        contextScore: (cand: String) -> Double,
    ): TouchReading? {
        val beam = TouchBeamDecoder.decode(
            points = points,
            typed = typed,
            index = prefixIndex,
            layout = layout,
            maxResults = BEAM_CANDIDATES,
        )
        if (beam.isEmpty()) return null

        val scored = HashMap<String, Double>(beam.size * 2)
        // Tap cost per beam candidate, kept so the caller can tell a near-boundary slip (trustworthy enough
        // to swap in silently) from a candidate a whole key away (offer it, but don't act on it).
        val costs = HashMap<String, Float>(beam.size)
        for (candidate in beam) {
            val f = freq[candidate.word] ?: continue
            scored[candidate.word] = TouchScoring.score(f, candidate.cost, contextScore(candidate.word))
            costs[candidate.word] = candidate.cost
        }
        // Length-changing slips (a letter dropped or typed twice) are invisible to the beam.
        for (edit in EditDistance.edits1(folded, alphabet)) {
            if (edit.length == folded.length) continue
            val f = freq[edit] ?: continue
            scored.putIfAbsent(edit, TouchScoring.lmPrior(f) + TOUCH_LENGTH_PENALTY + contextScore(edit))
        }
        if (scored.isEmpty()) return null
        val ranked = scored.entries.sortedByDescending { it.value }.take(maxCount)
        return TouchReading(words = ranked.map { it.key }, topCost = costs[ranked.first().key], scores = scored)
    }

    /**
     * The words [folded] is the beginning of, one to [maxExtra] letters longer, with their frequencies, as
     * folded keys in index order (keyboards project, phase 3): what a word cut short at Space was on its way
     * to. Unlike [completionsByString] and [completionsByTouch], the typed letters are taken as they stand.
     *
     * Letters only: a word that goes on with an apostrophe is a contraction still being written out. An
     * apostrophe ends the composing word, so `didn` would be completed to `didn't` the moment its apostrophe
     * is typed, and the `'t` the typist goes on to type would follow it a second time.
     */
    fun cutShort(folded: String, prefixIndex: TouchBeamDecoder.PrefixIndex, maxExtra: Int): List<Pair<String, Int>> {
        val words = prefixIndex.words
        val freqs = prefixIndex.freqs
        if (freqs.size != words.size || folded.isEmpty()) return emptyList()
        val range = prefixIndex.rangeOf(folded)
        if (range < 0) return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        for (i in (range ushr 32).toInt() until (range and 0xFFFFFFFFL).toInt()) {
            val word = words[i]
            if (word.length - folded.length !in 1..maxExtra) continue
            if (word.substring(folded.length).all { it.isLetter() }) out.add(word to freqs[i])
        }
        return out
    }

    /** How many of a prefix reading's most frequent words are considered as completions of it. */
    private const val COMPLETIONS_PER_READING = 2

    /**
     * Longer words the taps may be the *beginning* of, as folded keys, best first (issue #381).
     *
     * Everything else here reads the taps as a whole word, and the completion walk in `suggest()` reads
     * the typed string as a prefix exactly as it stands. So a slip inside a half-typed word — `dixt` on
     * the way to `dictionary` — reached neither: the walk has nothing starting with `dixt`, and no word
     * of four letters is `dictionary`. The beam already holds the answer, though: `dict` survives its last
     * tap as a range of dictionary entries. This offers the most frequent words of the cheapest such
     * ranges, scored like a beam candidate (prior − tap cost + context).
     *
     * The reading that is exactly what was typed is skipped: its words are the walk's ordinary
     * completions, and offering them twice would only crowd the strip.
     */
    fun completionsByTouch(
        points: FloatArray,
        typed: String,
        folded: String,
        prefixIndex: TouchBeamDecoder.PrefixIndex,
        layout: KeyProximityInfo.Layout,
        maxCount: Int,
        contextScore: (cand: String) -> Double,
    ): List<String> {
        val words = prefixIndex.words
        val freqs = prefixIndex.freqs
        if (freqs.size != words.size) return emptyList()
        val taps = points.size / 2
        val scored = HashMap<String, Double>()
        val bestAt = IntArray(COMPLETIONS_PER_READING)
        for (reading in TouchBeamDecoder.decodePrefixes(points, typed, prefixIndex, layout)) {
            if (folded.length == taps && words[reading.lo].startsWith(folded)) continue
            mostFrequent(prefixIndex, reading.lo, reading.hi, longerThan = taps, into = bestAt)
            for (i in bestAt) {
                if (i < 0) continue
                val word = words[i]
                val score = TouchScoring.score(freqs[i], reading.cost, contextScore(word))
                if (score > (scored[word] ?: Double.NEGATIVE_INFINITY)) scored[word] = score
            }
        }
        return scored.entries.sortedByDescending { it.value }.take(maxCount).map { it.key }
    }

    /**
     * The same question asked of the typed string instead of the taps: longer words that begin with
     * something one edit away from [folded], as folded keys, best first (issue #381).
     *
     * It covers what the beam cannot see, for the same reason [byEditDistance] does for whole words: a
     * transposition inside the prefix (both keys hit dead-centre, in the wrong order), a letter dropped or
     * typed twice (no tap to be wrong about), and a key nowhere near the right one. `conseqd` is
     * `conseq` with one tap too many, and `vecau` is `becau` one key over — neither is a prefix of anything
     * as typed.
     *
     * Each variant is ranked by the frequency of the word it leads to and by how plausible the edit is,
     * on the same terms [byEditDistance] uses for whole words.
     */
    fun completionsByString(
        folded: String,
        prefixIndex: TouchBeamDecoder.PrefixIndex,
        alphabet: Set<Char>,
        maxCount: Int,
        sqDistance: (Char, Char) -> Float?,
        contextScore: (cand: String) -> Double,
    ): List<String> {
        val words = prefixIndex.words
        val freqs = prefixIndex.freqs
        if (freqs.size != words.size || folded.length < MIN_COMPLETION_PREFIX) return emptyList()
        val scored = HashMap<String, Double>()
        val bestAt = IntArray(COMPLETIONS_PER_READING)
        for (variant in EditDistance.edits1(folded, alphabet)) {
            // The typed string itself is the walk's business; anything shorter than a real prefix would
            // complete to half the dictionary.
            if (variant == folded || variant.length < MIN_COMPLETION_PREFIX) continue
            val range = prefixIndex.rangeOf(variant)
            if (range < 0) continue
            mostFrequent(
                prefixIndex, (range ushr 32).toInt(), (range and 0xFFFFFFFFL).toInt(),
                longerThan = maxOf(variant.length, folded.length), into = bestAt,
            )
            val edit = spatialLogLikelihood(folded, variant, sqDistance)
            for (i in bestAt) {
                if (i < 0) continue
                val word = words[i]
                val score = TouchScoring.lmPrior(freqs[i]) + edit + contextScore(word)
                if (score > (scored[word] ?: Double.NEGATIVE_INFINITY)) scored[word] = score
            }
        }
        return scored.entries.sortedByDescending { it.value }.take(maxCount).map { it.key }
    }

    /** Shortest prefix a completion is offered for; below it a prefix is too short to say anything. */
    private const val MIN_COMPLETION_PREFIX = 3

    /**
     * Both readers' completions as one list: alternating, the string reader's first. It sees the slips the
     * beam is blind to (a transposition, a dropped or doubled letter, a far key), and leading with it put
     * the intended word into the first three offers 26.0 % of the time against 20.5 % the other way round
     * (`PrefixSlipEvalTest`).
     */
    fun completions(byTouch: List<String>, byString: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (i in 0 until maxOf(byTouch.size, byString.size)) {
            byString.getOrNull(i)?.let { out.add(it) }
            byTouch.getOrNull(i)?.let { out.add(it) }
        }
        return out.toList()
    }

    /**
     * The fixes with the completions worked in (issue #381): the best completion takes the second slot
     * when it is a commoner word than the fix it would displace, and otherwise follows the fixes like the
     * rest. The first fix never moves, since that is the word the silent swap is decided about.
     *
     * The frequency test is what makes a completion safe to promote. Unconditionally in second place, the
     * intended word of a slip inside a half-typed word is among the first three offers 26.0 % of the time
     * — against 0.4 % before and 15.1 % with the completions merely appended — but a finished word with a
     * slip loses its right fix from the first three 4.1 % of the time. With the test it is 22.1 % against
     * 1.9 %; `PrefixSlipEvalTest` has the whole table.
     */
    fun withCompletions(fixes: List<String>, completions: List<String>, freqOf: (String) -> Int): List<String> {
        val best = completions.firstOrNull { it !in fixes } ?: return fixes
        val displaced = fixes.getOrNull(1)
        val promoted = displaced == null || freqOf(best) > freqOf(displaced)
        val out = LinkedHashSet<String>()
        if (promoted) {
            out.addAll(fixes.take(1))
            out.add(best)
        }
        out.addAll(fixes)
        out.addAll(completions)
        return out.toList()
    }

    /**
     * Fills [into] with the positions of the most frequent entries of `[lo, hi)` longer than [longerThan]
     * characters, most frequent first, -1 where there are fewer.
     */
    private fun mostFrequent(index: TouchBeamDecoder.PrefixIndex, lo: Int, hi: Int, longerThan: Int, into: IntArray) {
        val words = index.words
        val freqs = index.freqs
        into.fill(-1)
        for (i in lo until hi) {
            if (words[i].length <= longerThan) continue
            var slot = -1
            for (k in into.indices) {
                if (into[k] < 0 || freqs[i] > freqs[into[k]]) {
                    slot = k
                    break
                }
            }
            if (slot < 0) continue
            for (k in into.size - 1 downTo slot + 1) into[k] = into[k - 1]
            into[slot] = i
        }
    }

    /**
     * What the edit-distance reader offers the strip: [words] as folded keys, best first, and whether
     * distance 1 found nothing — in which case [words] came from distance 2, which this reader never trusts
     * enough to be swapped in silently.
     */
    class StringReading(val words: List<String>, val distance1Empty: Boolean)

    /**
     * The edit-distance reading the strip asks for: distance 1, and distance 2 where that found nothing —
     * but only when [allowDistance2], which the caller passes only when the beam had nothing to say.
     *
     * Distance 2 is what makes that restriction necessary. It walks every edit of every edit, measured at
     * 84 ms per word on a desktop JVM (p90 144 ms) against 0.19 ms for distance 1, and this runs on every
     * keystroke. Running it beside a beam that had already spoken bought nothing: in `ReaderMergeEvalTest`
     * the fixes found were the same to the word, with or without it. English has no use for this reader: its
     * decision searches two edits away under its own conditions ([CorrectionDecision]).
     */
    fun byString(
        folded: String,
        freq: Map<String, Int>,
        alphabet: Set<Char>,
        prefixIndex: TouchBeamDecoder.PrefixIndex?,
        sqDistance: (Char, Char) -> Float?,
        contextScore: (cand: String) -> Double,
        allowDistance2: Boolean,
        checkCancelled: () -> Unit = {},
    ): StringReading {
        val near = byEditDistance(folded, freq, alphabet, prefixIndex, MAX_CORRECTIONS, false, sqDistance, contextScore)
        if (near.isNotEmpty() || !allowDistance2 || folded.length > MAX_DISTANCE2_LEN) {
            return StringReading(near, near.isEmpty())
        }
        return StringReading(
            words = byEditDistance(
                folded, freq, alphabet, prefixIndex, MAX_CORRECTIONS, true, sqDistance, contextScore, checkCancelled,
            ),
            distance1Empty = true,
        )
    }

    /**
     * Dictionary words closest to (a misspelling of) [folded], as folded keys, best first. Distance 2 only
     * when [allowDistance2] and distance 1 found nothing, and only with a [prefixIndex] to search — its
     * words are [freq]'s keys, so without one there is nothing to find anyway.
     *
     * [sqDistance] is the squared distance between two keys in key-width², or null when the geometry does
     * not know one of them — which reduces the ranking to frequency alone.
     */
    fun byEditDistance(
        folded: String,
        freq: Map<String, Int>,
        alphabet: Set<Char>,
        prefixIndex: TouchBeamDecoder.PrefixIndex?,
        maxCount: Int,
        allowDistance2: Boolean,
        sqDistance: (Char, Char) -> Float?,
        contextScore: (cand: String) -> Double = { 0.0 },
        checkCancelled: () -> Unit = {},
    ): List<String> {
        var known: Set<String> = EditDistance.edits1(folded, alphabet).filterTo(HashSet()) { freq.containsKey(it) }
        if (known.isEmpty() && allowDistance2 && prefixIndex != null) {
            known = distance2(folded, alphabet, prefixIndex, checkCancelled)
        }
        // Noisy-channel ranking (Tier 1): combine the unigram prior with a keyboard-proximity likelihood,
        // so a fat-finger substitution of an adjacent key beats a merely more frequent but far-away word,
        // instead of ranking purely by frequency. Ties go alphabetically, so the order never depends on
        // how the candidates happened to be generated.
        val score = known.associateWith { channelScore(folded, it, freq[it] ?: 0, sqDistance, contextScore) }
        return known.sortedWith(compareByDescending<String> { score.getValue(it) }.thenBy { it }).take(maxCount)
    }

    /**
     * Every word of [index] two edits from [folded] — the same words to the last one as building every
     * edit of every edit ([EditDistance.edits1] twice) and looking each up (issue #381).
     *
     * That was the old way, and it built ~(54·n)² strings per keystroke: 40 ms for a three-letter typo and
     * 281 ms for a nine-letter one on a Galaxy A55 release build, on every key press of a word neither the
     * beam nor distance 1 could read. Here one depth-first walk goes through the sorted index with a budget
     * of two edits: a shared start is walked once, a branch ends the moment its prefix is no longer the
     * start of any word, and replacements and insertions only try characters that actually follow there.
     *
     * "Every edit of every edit" is the Damerau–Levenshtein distance with the edits applied one after the
     * other, and that allows one thing a left-to-right alignment does not see: two letters swapped with a
     * third inserted between them (`ab` → `bca`) or dropped from between them (`acb` → `ba`). Within a
     * budget of two those are the only such cases (Lowrance and Wagner's generalised transposition), so
     * they are the two extra moves below. `Distance2EquivalenceTest` checks the result against the old way,
     * word for word.
     *
     * [checkCancelled] is called every [CANCEL_CHECK_STEPS] steps, so a search the next key press has made stale stops.
     */
    fun distance2(
        folded: String,
        alphabet: Set<Char>,
        index: TouchBeamDecoder.PrefixIndex,
        checkCancelled: () -> Unit = {},
    ): Set<String> {
        val out = HashSet<String>()
        if (index.words.isNotEmpty()) {
            Distance2Walk(folded, alphabet, index, out, checkCancelled).walk(0, 0, index.words.size, 0, 2)
        }
        return out
    }

    /** How many steps of the two-edit walk go between checks for cancellation. */
    private const val CANCEL_CHECK_STEPS = 256

    /** The walk behind [distance2]: [typed] is read at `pos`, the index is narrowed to `[lo, hi)` at `depth`. */
    private class Distance2Walk(
        val typed: String,
        val alphabet: Set<Char>,
        val index: TouchBeamDecoder.PrefixIndex,
        val out: MutableSet<String>,
        val checkCancelled: () -> Unit,
    ) {
        private var steps = 0

        fun walk(pos: Int, lo: Int, hi: Int, depth: Int, budget: Int) {
            if (++steps % CANCEL_CHECK_STEPS == 0) checkCancelled()
            val n = typed.length
            // Everything typed has been read: the entry exactly this long, if there is one, is a word.
            if (pos == n) index.exactWord((lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL), depth)?.let { out.add(it) }
            // The typed character as it is.
            if (pos < n) index.narrow(lo, hi, depth, typed[pos]).let { if (it >= 0) walk(pos + 1, lo(it), hi(it), depth + 1, budget) }
            if (budget == 0) return
            // It was typed by mistake.
            if (pos < n) walk(pos + 1, lo, hi, depth, budget - 1)
            // It and the next one came out the wrong way round.
            if (pos + 1 < n) {
                val first = index.narrow(lo, hi, depth, typed[pos + 1])
                if (first >= 0) {
                    val second = index.narrow(lo(first), hi(first), depth + 1, typed[pos])
                    if (second >= 0) walk(pos + 2, lo(second), hi(second), depth + 2, budget - 1)
                }
            }
            index.forEachChild(lo, hi, depth) { ch, childLo, childHi ->
                if (ch in alphabet) {
                    // It should have been ch.
                    if (pos < n && ch != typed[pos]) walk(pos + 1, childLo, childHi, depth + 1, budget - 1)
                    // ch was left out here.
                    walk(pos, childLo, childHi, depth + 1, budget - 1)
                }
            }
            if (budget < 2) return
            // Swapped, with a letter left out between them: typed `ab`, meant `b?a`.
            if (pos + 1 < n) {
                val first = index.narrow(lo, hi, depth, typed[pos + 1])
                if (first >= 0) {
                    index.forEachChild(lo(first), hi(first), depth + 1) { ch, childLo, childHi ->
                        if (ch in alphabet) {
                            val third = index.narrow(childLo, childHi, depth + 2, typed[pos])
                            if (third >= 0) walk(pos + 2, lo(third), hi(third), depth + 3, 0)
                        }
                    }
                }
            }
            // Swapped, with a stray letter typed between them: typed `a?b`, meant `ba`.
            if (pos + 2 < n) {
                val first = index.narrow(lo, hi, depth, typed[pos + 2])
                if (first >= 0) {
                    val second = index.narrow(lo(first), hi(first), depth + 1, typed[pos])
                    if (second >= 0) walk(pos + 3, lo(second), hi(second), depth + 2, 0)
                }
            }
        }
    }

    private fun lo(packed: Long): Int = (packed ushr 32).toInt()

    private fun hi(packed: Long): Int = (packed and 0xFFFFFFFFL).toInt()

    /**
     * The corrections the strip offers when both readers have spoken: the beam's best, then the string
     * reader's best that is not already there, then whatever is left of either.
     *
     * The beam keeps the lead because the silent swap is decided from *its* top candidate's tap cost — the
     * word at index 0 has to be the word that evidence is about. The string reader is guaranteed one slot
     * rather than only the ones the beam left empty, because the beam rarely leaves any: on a
     * transposition it fills all three with wrong words half the time. Measured in `ReaderMergeEvalTest`
     * over 2,425 slips, the intended word is offered 94.1 % of the time against 85.7 % before, and 89.9 %
     * had the string reader only filled empty slots. The price is the beam's third offer: 16 of those
     * slips had their intended word there and lose it, against 219 that gain one.
     */
    fun merge(touch: List<String>, text: List<String>, maxCount: Int): List<String> {
        val out = LinkedHashSet<String>(maxCount * 2)
        for (w in touch) if (out.size < (maxCount - 1).coerceAtLeast(1)) out.add(w)
        text.firstOrNull { it !in out }?.let { if (out.size < maxCount) out.add(it) }
        for (w in touch) if (out.size < maxCount) out.add(w)
        for (w in text) if (out.size < maxCount) out.add(w)
        return out.toList()
    }

    // --- What English's decision asks about the letters ([CorrectionDecision]) ------------------------

    /** How many letters a word cut short at Space may be missing. */
    const val CUT_SHORT_MAX = 2

    /**
     * Squared distance in key-width units ([KeyProximityInfo.normSqDistance]) within which two keys count as
     * neighbours. Measured on a phone-sized layout: beside each other 1.3; the two keys above a bottom-row key
     * 2.8 and 4.1; two apart in a row 5.1 and further diagonals 5.8 and more.
     */
    internal const val NEAR_KEY_SQ = 4.3f
    internal const val VOWELS = "aeiou"

    /**
     * The numbers of the English corrector that are not weights of its decision ([CorrectionOdds]), together so that
     * the development replay can move them one at a time; the defaults are what ships. Every cost and score is in
     * [TouchScoring]'s nats.
     */
    data class Tuning(
        /**
         * The context bonus for a word the words before make p likely, [contextWeight] · ln(1 + p /
         * [contextReference]): nothing for a word never seen there, ln 2 · weight at the reference, and a nat
         * more for each e-fold beyond it, up to [contextCap].
         */
        val contextWeight: Double = 1.0,
        val contextReference: Double = 3e-5,
        /**
         * The most the context bonus gives: 1.25 times the whole frequency span ([TouchScoring.LM_SPAN]).
         * Uncapped it reached 10.4 nats, and 60 % of the triples it reads gave 6.9 or more, so being seen after
         * the words before acted almost as a switch over what frequency and the taps say. 5 is the lowest whole
         * cap the development replay does not object to: at 4 a triple's specific evidence is cut to a pair's,
         * and "east, west, south and noth" becomes `both`. A pseudo-count on the totals was tried too: up to
         * 1,000 it moved no development case, and it leaves the bonus unbounded.
         */
        val contextCap: Double = 5.0,
        /** A triple seen fewer times than this falls back to the pair. */
        val tripleMinCount: Int = 10,
        /**
         * Capitals that depend on meaning ([LatinLanguageProvider.capitalByContext]): how often, and how many
         * times more often than the lowercase form, the word before must be followed by the capital. Chosen on
         * the corpus's held-out tenth with a table counted from the rest: at 3 and 3 the rule was right 92.7 %
         * of the times it wrote a capital, at 10 and 10 98.0 %, and "the apple" (50 against 247 for "the Apple")
         * stays as typed.
         */
        val capitalMinCount: Int = 10,
        val capitalRatio: Double = 10.0,
        /**
         * Real-word typos ([RealWords], keyboards project, phase 6): a typed word of [realWordMinLength] letters or
         * more, and as frequent as [realWordTypedMinFreq] (a rarer word, `rime` or `nave`, is more often meant than
         * slipped into), that is one typing slip from a word of [realWordMinFreq] or more. That word leads the strip
         * when the words before favour it by [realWordStrip] nats of the context score or more, for a typed word of
         * [realWordStripMinLength] letters or more: the strip is asked at every key press, and two letters are most
         * often the start of a longer word (`an` of `and`). Once the next word is finished it replaces the typed one
         * when the words before favour it by [realWordBefore] or more and the next word by [realWordAfter] or more,
         * and both together by [realWordTotal]. Chosen offline on the shipped tables, where it damaged 0.07 words in
         * 100 of correct web text and none of the development text. A partner that adds or drops the first letter
         * (`or` and `for`) counts only with [realWordFirstLetter].
         */
        val realWordMinFreq: Int = 200,
        val realWordTypedMinFreq: Int = 140,
        val realWordMinLength: Int = 2,
        val realWordStrip: Double = 3.0,
        val realWordStripMinLength: Int = 3,
        val realWordFirstLetter: Boolean = false,
        val realWordBefore: Double = 3.0,
        val realWordAfter: Double = 1.0,
        val realWordTotal: Double = 0.0,
        /**
         * Two words typed as one ([splits]) are weighed where each is of the list at [splitMinFreq] or more, and the
         * words before that first word and the first word itself expect the second by [splitMinPair] or more (the
         * triple, else the pair). A compound written as one word on purpose (`photobomb`, `rideshare`) has two words
         * the tables seldom see side by side. With [weighSplits] off, none is weighed and nothing about them is asked.
         */
        val splitMinFreq: Int = 200,
        val splitMinPair: Double = 4.5,
        val weighSplits: Boolean = true,
        /**
         * Where this user's taps land ([TapOffsets], keyboards project, phase 8): used at all ([tapOffsetsApplied]);
         * a tap [tapOffsetMemory] taps back keeps 1/e of its weight; a group of keys moves its keys once
         * [tapOffsetMinTaps] taps' worth of weight stands behind it, by its mean offset times [tapOffsetScale], at
         * most [tapOffsetCap] key pitches across and down; a key's own taps count against [tapOffsetKeyPrior] taps of
         * its group's mean (infinite: the group's mean alone). Chosen on the learning replay (16 TSI people): a cap of
         * 0.3 fixed as much with noisy taps, but six times turned a word typed at the key centres into another word.
         * The habit shows after a few sentences: on 13,900 words typed with those people's own taps, waiting for 100 taps
         * instead of 25 fixes eight slips fewer and spares nothing, and a prior of 20 changes nothing.
         */
        val tapOffsetsApplied: Boolean = true,
        val tapOffsetMemory: Int = 2000,
        val tapOffsetMinTaps: Int = 25,
        val tapOffsetCap: Double = 0.2,
        val tapOffsetScale: Double = 1.0,
        val tapOffsetKeyPrior: Double = Double.POSITIVE_INFINITY,
        /**
         * Missing apostrophes that leave a real word ([ApostrophePairs], keyboards project, apostrophe pairs): used at
         * all ([apostrophePairs]). Once the next word is typed, a plain word becomes its contraction where the
         * contraction leads by more than its pair's limit below, in nats of both tables together, rounded to four places
         * ([ApostrophePairs.exceeds]): [ApostrophePairs.Limits.seen] where the next word was counted beside either form,
         * [ApostrophePairs.Limits.unseen] where it was not, or is a number or a symbol. At Space the lead only ranks the
         * strip.
         *
         * Tuned where the revision acts, the next word typed after a space (`benchmark/lm/apostrophe_check.py reach`;
         * reports/apostrophe-offline-check.md), on held-out web text no table was counted from (Leipzig's Canadian
         * package): `seen`, the smallest lead that changes at most 1 % of the plain word's correct uses with a counted
         * next word (0.5 % for `your`), and never less than a lead; `unseen`, the larger of the pair's limit at Space and
         * its `seen` one, and, where 100 correct uses or more tune it, of its own budget's limit. Neither lies below the
         * pair's largest lead among the development words meant as typed, rounded up to a tenth. The correct uses of all
         * but `were` and `well` were read by hand, since web text holds the slip itself. Correct uses changed (two-fold
         * in brackets) and the contraction's uses put back, written without the apostrophe, seen and unseen:
         *  - `were` 0.6908 / 1.8714 (its own; the larger rule's 1.6490 changed 32 of 3,086, budget 30):
         *    288 of 33,106 (322) and 23 of 3,086 (28); put back 2,987 of 4,028 and 72 of 143;
         *  - `its` 2.2951 / 3.0518: 187 of 18,714 (197), 21 of 2,961 (21); 13,947 of 15,113, 96 of 715;
         *  - `your`, a lead / 1.3898: 97 of 45,174 (97), 19 of 4,465 (18); 3,429 of 3,756, 40 of 232;
         *  - `well`, a lead / 0.5858 (its own; a lead changed 9 of 512, budget 5): 34 of 11,870 (34), 4 of 512 (7);
         *    1,139 of 1,258, 35 of 114;
         *  - `lets` 2.8856 / 3.5919: 1 of 306 (3), 1 of 32 (1); 930 of 945, 51 of 87;
         *  - `cant` 4.6 / 5.6422: no correct use where the revision acts (the two that set the offline check's 10.37,
         *    "(Cant. viii." and "Cant, A.", are followed by a mark), so the development floor: its rare senses lead by
         *    0.60 to 4.57. Puts back 2,973 of 3,061 and 47 of 181;
         *  - `wont`, a lead / 4.2344: 0 of 12, 0 of 1; 1,287 of 1,295, 45 of 131;
         *  - `ill` 5.8163 / 8.1511: 2 of 225 (2), 0 of 54; 1,507 of 1,543, 68 of 155;
         *  - `hell`, a lead / 1.6583: 0 of 126, 0 of 36; 107 of 113, 10 of 37;
         *  - `wed` 5.2 (the development floor; tuned 3.5459) / 7.3183: 0 of 4, 0 of 10 (1); 298 of 311, 6 of 49.
         *
         * Together, 677 correct uses changed where the revision acts (731 two-fold) against 835 for one limit a pair
         * tuned on every position, and 29,074 of 33,267 contractions put back against 28,125. On the development cases:
         * 99 of 112 missing apostrophes, at least half in each pair, and none of the 109 plain words meant as typed.
         *
         * [apostropheCantWontAtSpace]: whether Space still restores `can't` and `won't` where the word list makes them
         * far commoner than `cant` and `wont` (the restoration's `CONTRACTION_MARGIN`), as it did before the pairs. Off,
         * Space leaves both to the revision, as it leaves the other eight words: on the development cases, the Space
         * rule turned 11 of the 13 meant as typed ("a noticeable cant", "cats are wont to nap") into contractions.
         */
        val apostrophePairs: Boolean = true,
        val apostropheWere: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 0.6908, unseen = 1.8714),
        val apostropheIts: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 2.2951, unseen = 3.0518),
        val apostropheYour: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 0.0, unseen = 1.3898),
        val apostropheWell: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 0.0, unseen = 0.5858),
        val apostropheLets: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 2.8856, unseen = 3.5919),
        val apostropheCant: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 4.6, unseen = 5.6422),
        val apostropheWont: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 0.0, unseen = 4.2344),
        val apostropheIll: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 5.8163, unseen = 8.1511),
        val apostropheHell: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 0.0, unseen = 1.6583),
        val apostropheWed: ApostrophePairs.Limits = ApostrophePairs.Limits(seen = 5.2, unseen = 7.3183),
        val apostropheCantWontAtSpace: Boolean = false,
    ) {
        /** What [plain]'s contraction must lead by to be put in its place ([apostropheWere] and the rest), or null. */
        fun apostropheThreshold(plain: String): ApostrophePairs.Limits? = when (plain) {
            "were" -> apostropheWere
            "its" -> apostropheIts
            "your" -> apostropheYour
            "well" -> apostropheWell
            "lets" -> apostropheLets
            "cant" -> apostropheCant
            "wont" -> apostropheWont
            "ill" -> apostropheIll
            "hell" -> apostropheHell
            "wed" -> apostropheWed
            else -> null
        }

        fun context(p: Double): Double =
            if (p <= 0.0) 0.0 else minOf(contextCap, contextWeight * ln(1.0 + p / contextReference))
    }

    /**
     * Two words typed as one, as [splits] reads them (keyboards project, phase 7): [first] and [second], with the space
     * between them left out, or typed as [spaceTypedAs].
     */
    class Split(val first: String, val second: String, val spaceTypedAs: Char? = null) {
        /** Both words with the space between them, as the decision names the reading. */
        val text: String get() = "$first $second"
    }

    /**
     * Every way [folded] reads as two words of [freq] typed as one (keyboards project, phase 7): with the space between
     * them left out (`forthe`), or typed as a letter of [besideSpace], those whose keys sit beside the space bar
     * (`thisbis`, [KeyProximityInfo.Layout.besideSpaceBar]). Both words are at [minFreq] or more, and of two letters or
     * more but for `a` and `i`. Which of them was meant, if any, is for [CorrectionDecision] to weigh.
     *
     * A letter is not read as the space where it begins a word of the list with what follows it: `wideband` is no
     * "wide and", `oncall` no "on all" and `tryna` no "try a". Words such as `and`, `a` and `on` follow almost any
     * word, so the words before would vouch for the reading; but `band`, `call` and `na` show the letter was typed.
     *
     * Nor is the second word `or` or a lone `i`: in the four Leipzig packages, a word that ends so was far more often
     * written as one on purpose than typed for two. `payor`, `offeror` and `acceptor` end as agent nouns do, and `tipi`
     * and `sitesi` are no "tip I" or "sites I".
     */
    fun splits(folded: String, freq: Map<String, Int>, besideSpace: Set<Char>, minFreq: Int): List<Split> {
        fun isWord(part: String) = (part.length >= 2 || part == "a" || part == "i") && (freq[part] ?: 0) >= minFreq
        fun mayEnd(second: String) = second != "or" && second != "i"
        val out = ArrayList<Split>()
        for (i in 1 until folded.length) {
            val first = folded.substring(0, i)
            if (!isWord(first)) continue
            val rest = folded.substring(i)
            val restIsWord = isWord(rest)
            if (restIsWord && mayEnd(rest)) out.add(Split(first, rest))
            val afterLetter = rest.substring(1)
            if (folded[i] in besideSpace && !restIsWord && isWord(afterLetter) && mayEnd(afterLetter)) {
                out.add(Split(first, afterLetter, folded[i]))
            }
        }
        return out
    }

    /**
     * Whether [folded] is drawn out the way chat draws words out: three or more of one letter at its end (`pleaseee`,
     * `sooo`, `tiredddd`), or three of one vowel anywhere (`gooood`) (keyboards project, phase 5). Two edits away
     * lies the plain word, which is not what was meant. Three of a consonant inside a word are as often a slip
     * (`suppprt`), and those still search.
     */
    fun isElongated(folded: String): Boolean {
        val n = folded.length
        if (n >= 3 && folded[n - 1] == folded[n - 2] && folded[n - 2] == folded[n - 3]) return true
        for (i in 2 until n) {
            if (folded[i] in VOWELS && folded[i] == folded[i - 1] && folded[i] == folded[i - 2]) return true
        }
        return false
    }

    /**
     * Whether [folded] is what a contraction the dictionary lists starts with, up to its apostrophe: `hadn` of
     * `hadn't` (keyboards project, phase 3). The apostrophe typed next ends the composing word, so a fix of the
     * stem is taken there and the rest of the contraction is typed after it: "hadn't" became "hand't", set back
     * only when Space happened to correct that in turn. Possessives are left out: the stems they would
     * protect are names, which the spelling rule already leaves alone in mid-sentence, and the dictionary's
     * own few, `os's` and `ge's`, would keep slips such as `os` from ever being fixed.
     */
    fun beginsContraction(folded: String, prefixIndex: TouchBeamDecoder.PrefixIndex): Boolean {
        val range = prefixIndex.rangeOf("$folded'")
        if (range < 0) return false
        val words = prefixIndex.words
        return ((range ushr 32).toInt() until (range and 0xFFFFFFFFL).toInt()).any { i ->
            words[i].substring(folded.length + 1) in CONTRACTION_ENDINGS
        }
    }

    /** What follows the apostrophe of an English contraction: `n't`, `'re`, `'ve`, `'ll`, `'d`, `'m`. */
    private val CONTRACTION_ENDINGS = setOf("t", "re", "ve", "ll", "d", "m")

    /** [bare] with an apostrophe where a contraction has it, whether there is such a word or not: `don't` of `dont`. */
    fun withItsApostrophe(bare: String): String? =
        (CONTRACTION_ENDINGS.firstOrNull { bare.endsWith(it) } ?: "s".takeIf { bare.endsWith(it) })
            ?.takeIf { bare.length > it.length }
            ?.let { bare.dropLast(it.length) + "'" + it }

    /**
     * True when [cand] is one of the edits a typist makes from [typed]: a missing letter, an extra letter beside
     * its neighbour, a doubled letter, two neighbours swapped, or one letter replaced by a near key or by another
     * vowel (v2). [sqDistance] measures two keys as [KeyProximityInfo.normSqDistance] does.
     */
    fun isTypingSlip(typed: String, cand: String, sqDistance: (Char, Char) -> Float?): Boolean =
        when (typed.length - cand.length) {
            1 -> isExtraLetterSlip(typed, cand, sqDistance)
            -1 -> true
            0 -> {
                val diffs = typed.indices.filter { typed[it] != cand[it] }
                when (diffs.size) {
                    1 -> {
                        val a = typed[diffs[0]]
                        val b = cand[diffs[0]]
                        (a in VOWELS && b in VOWELS) || (sqDistance(a, b) ?: Float.MAX_VALUE) <= NEAR_KEY_SQ
                    }
                    2 -> isSwap(typed, cand)
                    else -> false
                }
            }
            else -> false
        }

    /** True when [typed] is [cand] with two neighbouring letters swapped. */
    private fun isSwap(typed: String, cand: String): Boolean {
        if (typed.length != cand.length) return false
        val i = typed.indices.firstOrNull { typed[it] != cand[it] } ?: return false
        return i + 1 < typed.length && typed[i] == cand[i + 1] && typed[i + 1] == cand[i] &&
            typed.substring(i + 2) == cand.substring(i + 2)
    }

    /** True when [typed] is [cand] with one extra letter that doubles or sits beside a neighbouring letter. */
    private fun isExtraLetterSlip(typed: String, cand: String, sqDistance: (Char, Char) -> Float?): Boolean =
        typed.indices.any { i ->
            typed.removeRange(i, i + 1) == cand &&
                listOfNotNull(typed.getOrNull(i - 1), typed.getOrNull(i + 1)).any { n ->
                    n == typed[i] || (sqDistance(n, typed[i]) ?: Float.MAX_VALUE) <= NEAR_KEY_SQ
                }
        }

    /**
     * The share of the context score the string reader's [channelScore] takes, for English (keyboards project,
     * phase 3). Its prior, ln(freq + 1), spans ln(256 / 129) ≈ 0.69 nats over the whole dictionary, against
     * [TouchScoring.LM_SPAN]'s 4: read at full weight, the context would outweigh any difference in frequency.
     * At this ratio it means the same share of the prior in both readers. The caller scales what it passes, so
     * every other language reads exactly the context it read before.
     */
    val STRING_CONTEXT_SCALE = ln(256.0 / 129.0) / TouchScoring.LM_SPAN

    /**
     * Noisy-channel score for ranking a correction candidate: log unigram prior + log likelihood that
     * [typed] is a mis-tap of [cand] given the keyboard geometry (Tier 1) + the context bonus [contextScore]
     * gives [cand] (Tier 2). Higher is better.
     */
    private fun channelScore(
        typed: String,
        cand: String,
        freq: Int,
        sqDistance: (Char, Char) -> Float?,
        contextScore: (String) -> Double,
    ): Double = ln((freq + 1).toDouble()) + spatialLogLikelihood(typed, cand, sqDistance) + contextScore(cand)

    /**
     * log P(typed | cand): near-key substitutions cost little, far ones a lot (Gaussian over key distance);
     * an adjacent transposition (finger-order slip) is a flat cost independent of distance; insert/delete
     * candidates get a flat penalty so the frequency prior orders them. Neutral when key geometry is
     * unavailable (layout not captured yet), which reduces this to frequency-only ranking.
     */
    private fun spatialLogLikelihood(typed: String, cand: String, sqDistance: (Char, Char) -> Float?): Double {
        if (typed.length != cand.length) return LENGTH_DIFF_PENALTY
        if (isAdjacentTransposition(typed, cand)) return TRANSPOSE_PENALTY
        var cost = 0.0
        for (i in typed.indices) {
            if (typed[i] == cand[i]) continue
            val d2 = sqDistance(typed[i], cand[i])?.toDouble() ?: NEUTRAL_SUB_SQDIST
            cost += d2 / (2.0 * PROX_SIGMA2)
        }
        return -cost
    }

    /** True if [b] is [a] with exactly one pair of adjacent characters swapped (a transposition). */
    private fun isAdjacentTransposition(a: String, b: String): Boolean {
        if (a.length != b.length || a.length < 2) return false
        var i = 0
        while (i < a.length && a[i] == b[i]) i++
        if (i >= a.length - 1) return false
        if (a[i] != b[i + 1] || a[i + 1] != b[i]) return false
        for (j in i + 2 until a.length) if (a[j] != b[j]) return false
        return true
    }
}
