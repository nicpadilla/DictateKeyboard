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
 * Where the finger actually landed for each character of the word currently being composed (issue #242).
 *
 * The keyboard resolves every tap to its nearest key and then throws the coordinate away, which is exactly
 * the information the autocorrect needs: "n" tapped dead-centre and "n" tapped halfway towards "m" are the
 * same character but very different evidence. This object keeps that evidence for the composing word so
 * [TouchBeamDecoder] can decode from the taps instead of from the already-resolved string.
 *
 * **The trace is self-validating.** [pointsFor] hands out coordinates only if the recorded characters still
 * spell the word the caller is asking about. Anything that desyncs the two — pasting, moving the cursor, a
 * hardware keyboard, a glide commit, text arriving from dictation — simply yields null and the caller falls
 * back to the classic edit-distance path. That is far more robust than trying to hook every such site.
 *
 * **The word finished last is kept too** ([wordEnded], [finishedPointsFor]), under the same rule, because the next word
 * can still show it to be a slip ([ListedSlips]), and where its taps landed is half of that question. It is one word,
 * held in memory until the next one ends or the field changes.
 *
 * Written from the UI thread (touch handling), read from a background coroutine (suggestion generation),
 * hence the synchronization.
 */
object TouchTrace {

    /** Longest word we keep evidence for; beyond this the trace is dropped and autocorrect falls back. */
    private const val MAX_LENGTH = 48

    /** Marks a character the user chose deliberately (long-press accent picker), where position is moot. */
    private const val EXACT = Float.NaN

    /**
     * Where the keys write: the app's field, or the bar that translates what is typed into it. A word begun in one of
     * them stands there still when the other gets the keys in the middle of it.
     */
    enum class Place { APP, BAR }

    /** What is recorded of the words typed in one [Place]. */
    private class Record {
        val chars = StringBuilder(MAX_LENGTH)
        val xs = FloatArray(MAX_LENGTH)
        val ys = FloatArray(MAX_LENGTH)
        var coordsValid = true
        var beforeApostrophe: String? = null
        var finished: Finished? = null
    }

    private val records = Place.entries.associateWith { Record() }
    private var record = records.getValue(Place.APP)

    private val chars get() = record.chars
    private val xs get() = record.xs
    private val ys get() = record.ys

    // Position of the touch-down that is about to produce a character, in key-width units. Set when a key
    // is pressed and consumed when the resulting character is committed, so the coordinate travels with the
    // keystroke without threading it through the whole input-event plumbing.
    private var pendingX = EXACT
    private var pendingY = EXACT
    private var hasPending = false

    /**
     * Whether [xs]/[ys] still line up with [chars].
     *
     * Split from the character record for word learning (issue #318). A hardware keystroke produces a
     * character with no coordinates, which invalidates the *spatial* evidence but is still perfectly good
     * evidence that the word was **typed** — and "was this typed?" is the question that decides whether a
     * word may enter the user's vocabulary. Before this the two were one thing, so a character without a
     * tap threw the record away entirely.
     */
    private var coordsValid: Boolean
        get() = record.coordsValid
        set(value) { record.coordsValid = value }

    /** The word finished last with where each of its taps landed; never changed once made. */
    private class Finished(val word: String, val points: FloatArray, val correctedTo: String? = null)

    private var finished: Finished?
        get() = record.finished
        set(value) { record.finished = value }

    /** The keys write into [place] from here on, and its words are asked about. The tap just made goes along. */
    @Synchronized
    fun typeInto(place: Place) {
        record = records.getValue(place)
    }

    /** A character key was pressed at the given raw touch position (pixels). */
    @Synchronized
    fun pendingTap(xPx: Float, yPx: Float) {
        val p = KeyProximityInfo.normalize(xPx, yPx)
        if (p == null) {
            markPendingExact()
            return
        }
        pendingX = p[0]
        pendingY = p[1]
        hasPending = true
    }

    /**
     * The next character comes from a deliberate choice rather than a plain tap (long-press accent picker,
     * a popup selection). Recorded as certain: the decoder will not consider neighbouring keys for it.
     */
    @Synchronized
    fun markPendingExact() {
        pendingX = EXACT
        pendingY = EXACT
        hasPending = true
    }

    /**
     * A character reached the editor. Appends it together with the pending tap position; a character with
     * no pending tap (hardware keyboard, injected text) invalidates the trace, because from that point on
     * the coordinates no longer line up with the word.
     */
    @Synchronized
    fun commit(text: String) {
        if (text.length != 1 || chars.length >= MAX_LENGTH) {
            reset()
            return
        }
        val i = chars.length
        chars.append(text[0])
        if (hasPending) {
            xs[i] = pendingX
            ys[i] = pendingY
        } else {
            // A keystroke with no touch behind it — a hardware keyboard. The character is still recorded,
            // because it is what proves the word was typed; only the coordinates are gone from here on.
            coordsValid = false
        }
        hasPending = false
    }

    /**
     * The next character is about to go behind [composing], the word as it stands. What is recorded of another one is
     * let go of: a word swiped away over Backspace, sent by the app, typed over, or left by the cursor. Its letters
     * would stand in front of the next word's until that one ends, which would then count as not typed. The tap just
     * made stays, since it belongs to the character that follows.
     */
    @Synchronized
    fun goOnFrom(composing: String) {
        if (chars.isEmpty() || wasTypedForContext(composing)) return
        record.beforeApostrophe = null
        chars.setLength(0)
        coordsValid = true
    }

    /** Backspacing the space after a verified word resumes typing without inventing tap coordinates. */
    @Synchronized
    internal fun resumeWord(word: String) {
        reset()
        chars.append(word)
        coordsValid = false
        finished = null
    }

    /** A backspace removed the last character; drop its evidence so the trace stays aligned. */
    @Synchronized
    fun pop() {
        hasPending = false
        if (chars.isNotEmpty()) chars.setLength(chars.length - 1) else record.beforeApostrophe = null
    }

    /** Forget the composing word: it was replaced, or the editor state changed underneath us. */
    @Synchronized
    fun reset() {
        record.beforeApostrophe = null
        chars.setLength(0)
        hasPending = false
        coordsValid = true
    }

    /**
     * The composing word is finished: its taps are put aside for [finishedPointsFor], in place of those of the word
     * before it, and the next one starts afresh. Not at an apostrophe or a hyphen, where the word goes on: what was
     * typed before "don" in "don't" is still the word before. An end with nothing typed before it, a second space,
     * finishes no word and leaves the last one as it was.
     */
    fun wordEnded() = wordEnded(null)

    @Synchronized
    internal fun wordEnded(correctedTo: String?) {
        if (record.beforeApostrophe != null) {
            finished = null
        } else if (chars.isNotEmpty()) {
            val word = chars.toString()
            finished = pointsFor(word)?.let { Finished(word, it, correctedTo) }
        }
        reset()
    }

    /**
     * Neither the composing word nor the one before it stands in [place] any more: the keyboard works on another field
     * of an app, or the bar was closed. What is typed into the other one stands as it did.
     */
    @Synchronized
    fun forget(place: Place = Place.APP) {
        val left = records.getValue(place)
        left.finished = null
        left.beforeApostrophe = null
        left.chars.setLength(0)
        left.coordsValid = true
        if (record === left) hasPending = false
    }

    /** An apostrophe ends the composing region, but the next letter can join the same word again. */
    @Synchronized
    internal fun wordContinues(word: String, mark: Char?) {
        val prefix = word.takeIf { (mark == '\'' || mark == '’') && wasFullyTyped(it) }
        reset()
        record.beforeApostrophe = prefix
    }

    /** Check both parts of "don't" or "you're" without making them tap evidence for decoding or learning. */
    @Synchronized
    internal fun wasTypedForContext(word: String): Boolean {
        if (wasFullyTyped(word)) return true
        val prefix = record.beforeApostrophe ?: return false
        val boundary = prefix.length
        if (chars.isEmpty() || word.length != boundary + 1 + chars.length ||
            word[boundary] != '\'' && word[boundary] != '’' || !word.startsWith(prefix, ignoreCase = true)
        ) return false
        return chars.indices.all { chars[it].equals(word[boundary + 1 + it], ignoreCase = true) }
    }

    /**
     * Whether every character of [word] arrived through a key press, in that order (issue #318).
     *
     * This is the guarantee that nothing is learned from dictation, a paste, a glide or an accepted
     * suggestion — and it is deliberately the same self-validating shape as [pointsFor] rather than a
     * counter or a flag someone has to remember to clear. A counter would have said yes to a four-letter
     * dictation arriving after four typed characters; comparing the actual characters cannot.
     *
     * Case is ignored for the same reason [pointsFor] ignores it: shift is a key, not a different word.
     */
    @Synchronized
    fun wasFullyTyped(word: String): Boolean {
        if (word.isEmpty() || word.length != chars.length) return false
        for (i in word.indices) {
            if (!word[i].equals(chars[i], ignoreCase = true)) return false
        }
        return true
    }

    /**
     * Tap positions for [word], or null when the trace does not describe exactly that word (and the caller
     * must fall back). Returns a flat `[x0, y0, x1, y1, …]` copy so the decoder is unaffected by further
     * typing while it runs; NaN marks a character the user picked deliberately.
     */
    @Synchronized
    fun pointsFor(word: String): FloatArray? {
        if (!coordsValid) return null
        if (word.isEmpty() || word.length != chars.length) return null
        for (i in word.indices) {
            if (!word[i].equals(chars[i], ignoreCase = true)) return null
        }
        val out = FloatArray(word.length * 2)
        for (i in word.indices) {
            out[i * 2] = xs[i]
            out[i * 2 + 1] = ys[i]
        }
        return out
    }

    /**
     * [pointsFor] of the word finished last ([wordEnded]), or null where that was another word or one not typed tap by
     * tap. Two words spelled alike each have their own taps, the later one these. Whether [word] still stands where it
     * was finished is not known here; the keyboard asks that of the text before it changes anything.
     */
    @Synchronized
    fun finishedPointsFor(word: String): FloatArray? =
        finished?.takeIf { it.word.equals(word, ignoreCase = true) }?.points?.copyOf()

    /** The taps of the word Space replaced, only while its replacement is still the previous word. */
    @Synchronized
    internal fun replacedBy(word: String): Pair<String, FloatArray>? =
        finished?.takeIf { it.correctedTo == word }?.let { it.word to it.points.copyOf() }

    /** [word], finished last, with the capitals its keys gave it, not those Space may have put on it since, or null. */
    @Synchronized
    fun finishedAsKeyed(word: String): String? = finished?.word?.takeIf { it.equals(word, ignoreCase = true) }
}
