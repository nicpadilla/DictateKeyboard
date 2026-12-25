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
 * A dictionary's folded words, sorted, read letter by letter: what [TouchBeamDecoder.PrefixIndex] and the walks over it
 * search.
 *
 * A search compares single letters at single places, thousands of them for one key press, and keeps a handful of words.
 * So the letters are what is asked for, and a word becomes a string only once it is kept ([wordAt]). There is no
 * `words[i]` on purpose: in a [PackedWordList] it would look free and make a string every time.
 *
 * Sorted means by letter ([Char]), as [String.compareTo] and `Array<String>.sort()` do.
 */
abstract class WordList {
    abstract val size: Int

    abstract fun lengthOf(i: Int): Int

    /** The letter of word [i] at place [at], which has to be inside the word ([lengthOf]). */
    abstract fun charAt(i: Int, at: Int): Char

    /** Word [i] itself: a new string in a packed list, so only for a word that is kept. */
    abstract fun wordAt(i: Int): String

    fun isEmpty(): Boolean = size == 0

    fun startsWith(i: Int, prefix: String): Boolean {
        if (lengthOf(i) < prefix.length) return false
        for (at in prefix.indices) if (charAt(i, at) != prefix[at]) return false
        return true
    }
}

/** A list over strings that are there anyway: those another language's index shares with its maps, and the tests'. */
class StringWordList(private val words: Array<String>) : WordList() {
    override val size: Int get() = words.size
    override fun lengthOf(i: Int): Int = words[i].length
    override fun charAt(i: Int, at: Int): Char = words[i][at]
    override fun wordAt(i: Int): String = words[i]
}

/**
 * A list in two arrays, a tenth of what its strings would take: every word's [letters] one after the other, one byte
 * each, and where each word [starts], with the end of the last one behind them. One byte holds Latin-1, which is every
 * letter of an English or a German word; a list with others needs strings.
 */
class PackedWordList(private val letters: ByteArray, private val starts: IntArray) : WordList() {
    override val size: Int get() = starts.size - 1
    override fun lengthOf(i: Int): Int = starts[i + 1] - starts[i]
    override fun charAt(i: Int, at: Int): Char = (letters[starts[i] + at].toInt() and 0xFF).toChar()
    override fun wordAt(i: Int): String = String(letters, starts[i], lengthOf(i), Charsets.ISO_8859_1)

    /** The place of [word], or -1. */
    fun placeOf(word: String): Int = packedPlaceOf(letters, starts, word, 0, word.length)
}

/**
 * The place of `word[from until to]` among sorted strings that lie one after the other in [letters], one byte a letter,
 * string i in `letters[starts[i] until starts[i + 1]]`; or -1. A letter no byte can hold equals none of theirs.
 */
internal fun packedPlaceOf(letters: ByteArray, starts: IntArray, word: String, from: Int, to: Int): Int {
    val length = to - from
    var lo = 0
    var hi = starts.size - 2
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val start = starts[mid]
        val lengthThere = starts[mid + 1] - start
        val shared = minOf(length, lengthThere)
        var at = 0
        var difference = 0
        while (at < shared) {
            difference = (letters[start + at].toInt() and 0xFF) - word[from + at].code
            if (difference != 0) break
            at++
        }
        if (difference == 0) difference = lengthThere - length
        when {
            difference < 0 -> lo = mid + 1
            difference > 0 -> hi = mid - 1
            else -> return mid
        }
    }
    return -1
}

/**
 * This list without the strings at [places], a few of them, and without a copy of the others. A place below 0 is none.
 */
internal fun List<String>.without(places: Collection<Int>): List<String> {
    val whole = this
    val left = places.filter { it >= 0 }.distinct().sorted()
    if (left.isEmpty()) return whole
    // How many strings stand before each of them in the shorter list.
    val before = IntArray(left.size) { left[it] - it }
    return object : AbstractList<String>() {
        override val size: Int get() = whole.size - left.size

        override fun get(index: Int): String {
            // As many as stand at or before the place, which moves it that far.
            var lo = 0
            var hi = before.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (before[mid] <= index) lo = mid + 1 else hi = mid
            }
            return whole[index + lo]
        }
    }
}
