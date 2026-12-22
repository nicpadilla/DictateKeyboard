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
 * A word-level back-off n-gram model of up to three words, read from an ARPA file (keyboards project, apostrophe
 * pairs): the conversational n-grams [ApostrophePairs] weighs a word's two forms by. [lp10] is the log10 probability
 * of a word after the words before it as the ARPA format defines it: the longest n-gram the model holds, plus the
 * back-off weights of the histories it backed off from.
 *
 * Kept small, since the bundled file holds some 380,000 n-grams in 10.8 MB of text: each word once, in one blob sorted
 * by its UTF-8 bytes, an n-gram as its words' places in that order packed into one Long, and each value as the decimal
 * written in the file, packed into one Int ([pack]). Read back, a decimal is the double nearest to it, as any parser
 * of the text gives it, so the model computes what the offline check's reader of the same file computes
 * (`benchmark/lm/offline_check.py`'s `Arpa`), operation for operation.
 */
internal class BackoffModel private constructor(
    /** The words, sorted by their UTF-8 bytes; word i is `words[wordStart[i] until wordStart[i + 1]]`. */
    private val words: ByteArray,
    private val wordStart: IntArray,
    private val wordLp: IntArray,
    private val wordBo: IntArray,
    private val pairKeys: LongArray,
    private val pairLp: IntArray,
    private val pairBo: IntArray,
    private val tripleKeys: LongArray,
    private val tripleLp: IntArray,
) {
    /** How many words the model knows. */
    val size: Int get() = wordLp.size

    val isEmpty: Boolean get() = size == 0

    /** How many n-grams of two and three words it holds. */
    val pairs: Int get() = pairKeys.size
    val triples: Int get() = tripleKeys.size

    /** [word]'s place among the words the model knows, or -1 when it knows none such. */
    fun idOf(word: String): Int {
        val needle = word.toByteArray(Charsets.UTF_8)
        var lo = 0
        var hi = size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compareWord(mid, needle)
            when {
                c < 0 -> lo = mid + 1
                c > 0 -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    /**
     * log10 P([w] | [h1] [h2]), all three places of words the model knows: [h2] the word right before [w] and [h1] the
     * one before that, either -1 where there is none to condition on. As the ARPA format backs off: the 3-gram where
     * the model holds it, else the history's back-off weight plus the 2-gram's, else the word's back-off weight plus
     * the 1-gram's; a history the model does not hold weighs nothing.
     */
    fun lp10(w: Int, h1: Int, h2: Int): Double {
        if (h1 >= 0 && h2 >= 0) {
            val triple = tripleKeys.binarySearch(key(h1, h2, w))
            if (triple >= 0) return unpack(tripleLp[triple])
            val history = pairKeys.binarySearch(key(h1, h2))
            val bo = if (history >= 0) unpack(pairBo[history]) else 0.0
            return bo + lp10(w, -1, h2)
        }
        if (h2 >= 0) {
            val pair = pairKeys.binarySearch(key(h2, w))
            if (pair >= 0) return unpack(pairLp[pair])
            return unpack(wordBo[h2]) + unpack(wordLp[w])
        }
        return unpack(wordLp[w])
    }

    private fun compareWord(i: Int, needle: ByteArray): Int {
        var a = wordStart[i]
        val aEnd = wordStart[i + 1]
        var b = 0
        while (a < aEnd && b < needle.size) {
            // Unsigned, so that the order is code-point order above ASCII, as the file is sorted.
            val d = (words[a].toInt() and 0xFF) - (needle[b].toInt() and 0xFF)
            if (d != 0) return d
            a++
            b++
        }
        return (aEnd - wordStart[i]) - needle.size
    }

    companion object {
        val EMPTY = BackoffModel(
            ByteArray(0), IntArray(1), IntArray(0), IntArray(0), LongArray(0), IntArray(0), IntArray(0), LongArray(0),
            IntArray(0),
        )

        /** The bits of a word's place in an n-gram's key: two million words. */
        private const val ID_BITS = 21

        private fun key(a: Int, b: Int): Long = (a.toLong() shl ID_BITS) or b.toLong()

        private fun key(a: Int, b: Int, c: Int): Long =
            (a.toLong() shl (2 * ID_BITS)) or (b.toLong() shl ID_BITS) or c.toLong()

        /**
         * A decimal of [digits] read as a whole number, with [places] of them after the point, as one Int: the
         * number times 16 plus the places. The generator checks that every value of the file fits
         * (`tools/glide-dict/generate_apostrophes.py`): below 2^27, and 15 places at most.
         */
        private fun pack(digits: Int, places: Int): Int = digits * 16 + places

        /** 1 to 10^15, each exact as a double. */
        private val POWERS_OF_TEN = DoubleArray(16).also { powers ->
            powers[0] = 1.0
            for (i in 1 until powers.size) powers[i] = powers[i - 1] * 10.0
        }

        /**
         * The double nearest to the decimal [packed] holds. Both parts are exact as doubles, so the division rounds
         * once, to the nearest: what reading the decimal's text gives.
         */
        private fun unpack(packed: Int): Double = (packed shr 4).toDouble() / POWERS_OF_TEN[packed and 15]

        /**
         * Reads an ARPA file's [bytes]: the `\1-grams:`, `\2-grams:` and `\3-grams:` sections, each line
         * `log10 prob<TAB>words[<TAB>back-off weight]`; anything before, between and after is passed over, as a
         * header or the `\data\` counts. An n-gram whose words are not all among the 1-grams is left out, and so
         * are longer ones. Throws on a value it cannot keep exactly, so that a model it cannot read whole is not
         * read at all.
         */
        fun parse(bytes: ByteArray): BackoffModel {
            val reader = Reader(bytes)
            // First the words, in the order the file gives them; their places once sorted.
            val wordFrom = IntArrayList()
            val wordTo = IntArrayList()
            val wordLp = IntArrayList()
            val wordBo = IntArrayList()
            reader.section(1) { from, to, lp, bo ->
                wordFrom.add(from)
                wordTo.add(to)
                wordLp.add(lp)
                wordBo.add(bo)
            }
            val n = wordFrom.size
            if (n == 0) return EMPTY
            require(n < (1 shl ID_BITS)) { "too many words for an n-gram's key: $n" }
            var order = (0 until n).toList()
            if ((1 until n).any { compareSlices(bytes, wordFrom[it - 1], wordTo[it - 1], wordFrom[it], wordTo[it]) >= 0 }) {
                order = order.sortedWith { x, y -> compareSlices(bytes, wordFrom[x], wordTo[x], wordFrom[y], wordTo[y]) }
            }
            val wordStart = IntArray(n + 1)
            var length = 0
            for ((i, at) in order.withIndex()) {
                wordStart[i] = length
                length += wordTo[at] - wordFrom[at]
            }
            wordStart[n] = length
            val words = ByteArray(length)
            for ((i, at) in order.withIndex()) bytes.copyInto(words, wordStart[i], wordFrom[at], wordTo[at])
            val model = BackoffModel(
                words, wordStart, IntArray(n) { wordLp[order[it]] }, IntArray(n) { wordBo[order[it]] },
                LongArray(0), IntArray(0), IntArray(0), LongArray(0), IntArray(0),
            )
            val ids = IntArray(3)
            fun idsOf(from: Int, to: Int, count: Int): Boolean {
                var at = from
                for (k in 0 until count) {
                    var end = at
                    while (end < to && bytes[end] != SPACE) end++
                    if (end == at || (k < count - 1) == (end == to)) return false
                    ids[k] = model.idOfSlice(bytes, at, end)
                    if (ids[k] < 0) return false
                    at = end + 1
                }
                return true
            }
            val pairs = NgramList()
            reader.section(2) { from, to, lp, bo ->
                if (idsOf(from, to, 2)) pairs.add(key(ids[0], ids[1]), lp, bo)
            }
            val triples = NgramList()
            reader.section(3) { from, to, lp, _ ->
                if (idsOf(from, to, 3)) triples.add(key(ids[0], ids[1], ids[2]), lp, 0)
            }
            pairs.sort()
            triples.sort()
            return BackoffModel(
                words, wordStart, model.wordLp, model.wordBo, pairs.keys(), pairs.lps(), pairs.bos(), triples.keys(),
                triples.lps(),
            )
        }

        private const val SPACE = ' '.code.toByte()
        private const val TAB = '\t'.code.toByte()

        private fun compareSlices(bytes: ByteArray, aFrom: Int, aTo: Int, bFrom: Int, bTo: Int): Int {
            var a = aFrom
            var b = bFrom
            while (a < aTo && b < bTo) {
                val d = (bytes[a].toInt() and 0xFF) - (bytes[b].toInt() and 0xFF)
                if (d != 0) return d
                a++
                b++
            }
            return (aTo - aFrom) - (bTo - bFrom)
        }

        /** The lines of one n-gram section at a time, with each line's words and values found in place. */
        private class Reader(private val bytes: ByteArray) {
            /**
             * Calls [line] with where the words of each line of the `\<order>-grams:` section start and end, and its
             * value and back-off weight packed, 0 for a weight not written.
             */
            fun section(order: Int, line: (from: Int, to: Int, lp: Int, bo: Int) -> Unit) {
                val header = "\\$order-grams:".toByteArray(Charsets.US_ASCII)
                var at = 0
                var inside = false
                while (at < bytes.size) {
                    var end = at
                    while (end < bytes.size && bytes[end] != NEWLINE) end++
                    var lineEnd = end
                    if (lineEnd > at && bytes[lineEnd - 1] == RETURN) lineEnd--
                    if (lineEnd > at && bytes[at] == BACKSLASH) {
                        if (inside) return
                        inside = lineEnd - at == header.size && (header.indices).all { bytes[at + it] == header[it] }
                    } else if (inside && lineEnd > at) {
                        val tab1 = indexOf(TAB, at, lineEnd)
                        if (tab1 > at) {
                            val tab2 = indexOf(TAB, tab1 + 1, lineEnd)
                            val wordsEnd = if (tab2 < 0) lineEnd else tab2
                            val bo = if (tab2 < 0) 0 else decimal(tab2 + 1, lineEnd)
                            line(tab1 + 1, wordsEnd, decimal(at, tab1), bo)
                        }
                    }
                    at = end + 1
                }
            }

            private fun indexOf(byte: Byte, from: Int, to: Int): Int {
                for (i in from until to) if (bytes[i] == byte) return i
                return -1
            }

            /** The decimal written in `bytes[from until to]`, packed ([pack]). */
            private fun decimal(from: Int, to: Int): Int {
                var at = from
                val negative = at < to && bytes[at] == MINUS
                if (negative) at++
                var digits = 0L
                var places = -1
                var seen = 0
                while (at < to) {
                    val b = bytes[at]
                    when {
                        b == POINT && places < 0 -> places = 0
                        b in ZERO..NINE -> {
                            digits = digits * 10 + (b - ZERO)
                            seen++
                            if (places >= 0) places++
                        }
                        else -> throw IllegalArgumentException("not a decimal the model keeps: " + text(from, to))
                    }
                    at++
                }
                require(seen > 0 && places != 0 && places <= 15 && digits < (1L shl 27)) {
                    "not a decimal the model keeps: " + text(from, to)
                }
                return pack((if (negative) -digits else digits).toInt(), maxOf(places, 0))
            }

            private fun text(from: Int, to: Int) = String(bytes, from, to - from, Charsets.UTF_8)

            companion object {
                private const val NEWLINE = '\n'.code.toByte()
                private const val RETURN = '\r'.code.toByte()
                private const val BACKSLASH = '\\'.code.toByte()
                private const val MINUS = '-'.code.toByte()
                private const val POINT = '.'.code.toByte()
                private const val ZERO = '0'.code.toByte()
                private const val NINE = '9'.code.toByte()
            }
        }

        /** Growing primitive lists, so that reading 300,000 n-grams boxes none of them. */
        private class IntArrayList {
            private var items = IntArray(1024)
            var size = 0
                private set

            fun add(value: Int) {
                if (size == items.size) items = items.copyOf(size * 2)
                items[size++] = value
            }

            operator fun get(i: Int): Int = items[i]
        }

        private class NgramList {
            private var keys = LongArray(1024)
            private var lps = IntArray(1024)
            private var bos = IntArray(1024)
            private var size = 0

            fun add(key: Long, lp: Int, bo: Int) {
                if (size == keys.size) {
                    keys = keys.copyOf(size * 2)
                    lps = lps.copyOf(size * 2)
                    bos = bos.copyOf(size * 2)
                }
                keys[size] = key
                lps[size] = lp
                bos[size] = bo
                size++
            }

            /**
             * Sorted by key, as the file's order of words gives them; any other order is sorted here. Where an n-gram
             * is written twice, the later line counts, as a reader that fills a map from the file finds it.
             */
            fun sort() {
                if ((1 until size).all { keys[it - 1] < keys[it] }) return
                val order = (0 until size).sortedWith { x, y -> keys[x].compareTo(keys[y]).takeIf { it != 0 } ?: x - y }
                val k = LongArray(size)
                val l = IntArray(size)
                val b = IntArray(size)
                var n = 0
                for (i in order) {
                    if (n > 0 && k[n - 1] == keys[i]) n--
                    k[n] = keys[i]
                    l[n] = lps[i]
                    b[n] = bos[i]
                    n++
                }
                keys = k
                lps = l
                bos = b
                size = n
            }

            fun keys(): LongArray = keys.copyOf(size)
            fun lps(): IntArray = lps.copyOf(size)
            fun bos(): IntArray = bos.copyOf(size)
        }
    }

    /** [idOf] for the word written in `bytes[from until to]`, read in place. */
    private fun idOfSlice(bytes: ByteArray, from: Int, to: Int): Int {
        var lo = 0
        var hi = size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compareSlices(words, wordStart[mid], wordStart[mid + 1], bytes, from, to)
            when {
                c < 0 -> lo = mid + 1
                c > 0 -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    private fun compareSlices(a: ByteArray, aFrom: Int, aTo: Int, b: ByteArray, bFrom: Int, bTo: Int): Int {
        var i = aFrom
        var j = bFrom
        while (i < aTo && j < bTo) {
            val d = (a[i].toInt() and 0xFF) - (b[j].toInt() and 0xFF)
            if (d != 0) return d
            i++
            j++
        }
        return (aTo - aFrom) - (bTo - bFrom)
    }
}
