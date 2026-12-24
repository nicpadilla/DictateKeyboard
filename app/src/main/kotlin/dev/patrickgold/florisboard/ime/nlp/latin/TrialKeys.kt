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

import dev.patrickgold.florisboard.BuildConfig

/**
 * Every key of the word being typed, those a backspace took away again included, for the phone trial's typing log
 * (`TrialLog`): what was tapped, where, and how long the strip took to follow.
 *
 * [TouchTrace] keeps only what the word still holds, because that is all the corrector may go by. What the user erased
 * says more about their hands than anything else: `hpme`, three times backspace and `ome` is a tap on `p` that was
 * meant for `o`, by the user's own word.
 *
 * Kept in memory for one word, until it ends or the field changes. Written on the main thread, and by the suggestions'
 * thread as an answer is ready ([shown]), hence the synchronization.
 */
internal object TrialKeys {
    /** What stands in [Word.keys] for a backspace. */
    const val ERASED = '⌫'

    /** Keys kept of one word; one that takes more has none. */
    const val MAX_KEYS = 96

    /** On in the build that keeps the log, and in its tests. */
    @Volatile
    var isOn: Boolean = BuildConfig.TRIAL_LOG

    /**
     * The keys of a word that ended.
     *
     * [keys] holds them in order, [ERASED] for a backspace, and the space or mark that ended the word last, where one
     * did ([hasEnd]). [xs] and [ys] say where each was tapped, in key widths, NaN where nothing was: a letter picked
     * from the popup, a hardware keyboard, a backspace. [strip] says how many milliseconds after each key the strip had
     * its words, -1 where the next key came first. [firstAt] is when the first of them came ([now]), and [waited] how
     * long the space stood still for the answer, which [isLate] says did not come in time.
     */
    class Word(
        val keys: String,
        val xs: FloatArray,
        val ys: FloatArray,
        val strip: IntArray,
        val firstAt: Long,
        val waited: Int,
        val isLate: Boolean,
        val hasEnd: Boolean,
    )

    private val keys = StringBuilder(MAX_KEYS)
    private val xs = FloatArray(MAX_KEYS)
    private val ys = FloatArray(MAX_KEYS)
    private val at = LongArray(MAX_KEYS)
    private val strip = IntArray(MAX_KEYS)
    private var isTooLong = false

    /** Where the tap landed whose key has not been written yet. */
    private var tapX = Float.NaN
    private var tapY = Float.NaN

    /** How many keys came before the word's first: an answer that comes late is not taken for the next word's. */
    private var base = 0L

    private var waited = 0
    private var isLate = false

    /** Milliseconds on the clock [android.os.SystemClock.uptimeMillis] counts on as well, which tests do not have. */
    fun now(): Long = System.nanoTime() / 1_000_000

    /** A key went down at ([x], [y]), or was picked where the place says nothing (NaN). */
    @Synchronized
    fun tapped(x: Float, y: Float) {
        tapX = x
        tapY = y
    }

    /** [char] was typed by the key that went down last. */
    @Synchronized
    fun typed(char: Char, now: Long = now()) = add(char, now)

    /** A backspace took a character away. */
    @Synchronized
    fun erased(now: Long = now()) {
        tapped(Float.NaN, Float.NaN)
        add(ERASED, now)
    }

    /** The key pressed last, for [shown]. */
    @Synchronized
    fun last(): Long = base + keys.length

    /** The strip has its words for what stood there after [key] ([last]). */
    @Synchronized
    fun shown(key: Long, now: Long = now()) {
        val i = (key - base - 1).toInt()
        if (key <= base || i >= keys.length || strip[i] >= 0) return
        strip[i] = (now - at[i]).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }

    /** The space stood still for [ms] milliseconds for the word's answer, which came in time or not. */
    @Synchronized
    fun waited(ms: Long, isAnswered: Boolean) {
        waited = ms.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        isLate = !isAnswered
    }

    /**
     * The word ended with [end], or with no key of its own: its keys, or null where there are none. They are kept for
     * what follows where the word [goesOn], as at the apostrophe of `don't`.
     */
    @Synchronized
    fun take(end: Char? = null, goesOn: Boolean = false, now: Long = now()): Word? {
        val word = if (keys.isEmpty() || isTooLong) {
            null
        } else {
            if (end != null) add(end, now)
            Word(
                keys.toString(), xs.copyOf(keys.length), ys.copyOf(keys.length), strip.copyOf(keys.length),
                at[0], waited, isLate, hasEnd = end != null,
            )
        }
        if (!goesOn) clear()
        return word
    }

    /** Another field: what was typed belongs to the one before. */
    @Synchronized
    fun clear() {
        base += keys.length
        keys.setLength(0)
        isTooLong = false
        tapX = Float.NaN
        tapY = Float.NaN
        waited = 0
        isLate = false
    }

    private fun add(char: Char, now: Long) {
        val i = keys.length
        if (i == MAX_KEYS) {
            isTooLong = true
        } else {
            keys.append(char)
            xs[i] = tapX
            ys[i] = tapY
            at[i] = now
            strip[i] = -1
        }
        tapX = Float.NaN
        tapY = Float.NaN
    }

    /**
     * Where in [keys] the word [typed] begins: from there on they spell it once every backspace has done its work, and
     * before it lies what belongs to another word, typed before the cursor was put elsewhere. The earliest such place,
     * so that a first letter that was mended is among them, and the backspaces that went into the word before. -1 where
     * no place is one: the word was not typed here, or only finished here.
     */
    fun startOf(typed: String, keys: String): Int {
        for (start in 0..keys.length) if (spells(typed, keys, start)) return start
        return -1
    }

    private fun spells(typed: String, keys: String, start: Int): Boolean {
        val left = StringBuilder(keys.length)
        for (i in start until keys.length) {
            if (keys[i] != ERASED) left.append(keys[i]) else if (left.isNotEmpty()) left.setLength(left.length - 1)
        }
        return typed.isNotEmpty() && left.contentEquals(typed, ignoreCase = true)
    }
}
