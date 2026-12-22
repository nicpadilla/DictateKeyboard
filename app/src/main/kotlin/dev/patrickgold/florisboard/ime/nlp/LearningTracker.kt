/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.KeyProximityInfo

/**
 * What the keyboard keeps to learn from the words it finishes (issue #318; keyboards project, phase 8): the last word
 * typed, for the pair it forms with the next one, and the last word that ended, with its taps and the pair it closed,
 * until the next word ends and shows whether the user kept it. One class for the keyboard and the development replay,
 * so that the replay learns by the keyboard's own rules.
 *
 * Every word is judged by whether learning was allowed where it ended (`mayLearn`): a word typed in an incognito
 * field teaches nothing, even when the next word ends after incognito was switched off.
 */
internal class LearningTracker {
    /** A word that ended, as word learning takes it at once: [origin] says if every letter came from a key press. */
    class Stood(val word: String, val origin: WordOrigin)

    /** The taps of [word], typed at [start] in the editor (-1 where that is not known), on [layout]'s keys. */
    class Taps(val word: String, val start: Int, val points: FloatArray, val layout: KeyProximityInfo.Layout)

    /**
     * What a word teaches once the next one has ended with it still standing (phase 8): its [taps], and the pair it
     * closed, [pairBefore] then [word], when it formed one.
     */
    class Kept(val word: String, val taps: Taps?, val pairBefore: String?)

    /** The last word that ended, at [start], until the next word ends: its taps and the pair it closed, if any. */
    private class Pending(val word: String, val start: Int, val taps: Taps?, var pairBefore: String?)

    /**
     * The last word this keyboard saw finished that was genuinely typed where learning was allowed, so the pair it
     * forms with the next one can be learned (issue #318).
     *
     * Not cleared on cursor moves, because it does not need to be: [stood] only believes it when the text in front of
     * the new word actually ends with it. Same self-validating shape as `TouchTrace` — a remembered value that proves
     * itself against the editor beats a value that relies on every possible invalidation site having been found.
     */
    private var lastTypedWord: String? = null

    private var pending: Pending? = null

    /**
     * [word] ended, and stands as written: no correction was taken. [textBefore] is the field before it, [wasTyped]
     * whether every one of its characters came from a key press, and [mayLearn] whether learning is allowed here.
     * Returns what word learning takes now, or null for no word. The pair the word forms with the last one typed is
     * held with it until the next word ends ([wordEnded]); and it becomes the word the next one pairs with, when it
     * was typed where learning is allowed.
     */
    fun stood(word: String, textBefore: CharSequence, wasTyped: Boolean, mayLearn: Boolean): Stood? {
        if (word.isBlank()) {
            lastTypedWord = null
            return null
        }
        val pairBefore = if (wasTyped && mayLearn) {
            lastTypedWord?.takeIf { textBefore.trimEnd().endsWith(it, ignoreCase = true) }
        } else {
            null
        }
        pending?.takeIf { it.word == word }?.pairBefore = pairBefore
        lastTypedWord = word.takeIf { wasTyped && mayLearn }
        return Stood(word, if (wasTyped) WordOrigin.TYPED else WordOrigin.OTHER)
    }

    /** The word that ended was corrected, a correction was taken back, or a word deleted: no pair with the next one. */
    fun chainBroken() {
        lastTypedWord = null
    }

    /**
     * [word] was taken from the strip in place of the word being typed, at [start] after [textBefore], with [previous]
     * the word in front of it ("" for none): it ends the word before, whose taps and pair are returned when that one
     * stood ([wordEnded]); its own pair with [previous] is held until the next word ends; and the next word pairs
     * with it. Only where learning is allowed ([mayLearn]), and only with a [previous] that was itself typed or picked
     * here: a word dictated, pasted or there before teaches nothing, as [stood] has it.
     */
    fun picked(word: String, start: Int, textBefore: CharSequence, previous: String, mayLearn: Boolean): Kept? {
        val kept = pending?.keptBefore(textBefore, start)
        val pairBefore = previous.takeIf { mayLearn && it.isNotEmpty() && it.equals(lastTypedWord, ignoreCase = true) }
        pending = Pending(word, start, taps = null, pairBefore = pairBefore)
        lastTypedWord = word.takeIf { mayLearn }
        return kept
    }

    /**
     * A word ended (phase 8): [word] at [start] after [textBefore], the field before it, at [endingChar] (null for
     * Space). Returns what the word that ended before it teaches, when the user kept that one: it still stands right
     * before this one as it was typed, at its own place, and is not about to be revised ([revisingBefore], phase 6) —
     * so it was not undone, restored, deleted or revised before this word ended. Then holds this word until the next
     * word end, with its taps when it stands as typed ([asTyped]: no correction taken, every letter from a key press),
     * every character has its tap ([points], `TouchTrace.pointsFor`), it ended where a word cannot go on, not at an
     * apostrophe or a hyphen, and learning is allowed here ([mayLearn]). A word before that is about to be revised
     * pairs with nothing either.
     */
    fun wordEnded(
        word: String,
        start: Int,
        textBefore: CharSequence,
        asTyped: Boolean,
        endingChar: Char?,
        points: FloatArray?,
        layout: KeyProximityInfo.Layout?,
        revisingBefore: Boolean,
        mayLearn: Boolean,
    ): Kept? {
        if (word.isEmpty()) return null
        val kept = pending?.takeIf { !revisingBefore }?.keptBefore(textBefore, start)
        if (revisingBefore) lastTypedWord = null
        val goesOn = endingChar != null && endingChar in RevisionTracker.WORD_GOES_ON
        val taps = if (mayLearn && asTyped && !goesOn && points != null && layout != null &&
            points.size == 2 * word.length
        ) {
            Taps(word, start, points, layout)
        } else {
            null
        }
        pending = Pending(word, start, taps, pairBefore = null)
        return kept
    }

    /**
     * The field is sent, finished or searched, after [textBefore] (phase 8): the last word that ended stands as sent,
     * and no next word will come to show it, so what it teaches is returned now, when it still stands at the end of
     * [textBefore], with nothing but marks and spaces after it.
     */
    fun sent(textBefore: CharSequence): Kept? {
        val last = pending ?: return null
        pending = null
        return last.keptBefore(textBefore, textBefore.length, gapNeeded = false)
    }

    /** The keyboard starts on a field or leaves one: the word waiting there is no longer judged (phase 8). */
    fun letGo() {
        pending = null
    }

    companion object {
        /**
         * What [Pending] teaches when it still stands right before a word that starts at [start] after [textBefore]:
         * the text ends in it, as a whole word, with nothing but marks and spaces after it — at least one where
         * [gapNeeded], as between two words — at its own place where both are known; and its pair, when the word it
         * closed still stands right before it, with only spaces between. Null when it no longer stands, or has
         * nothing to teach.
         */
        private fun Pending.keptBefore(textBefore: CharSequence, start: Int, gapNeeded: Boolean = true): Kept? {
            if (taps == null && pairBefore == null) return null
            val gap = textBefore.takeLastWhile { !isWordChar(it) }
            if (gap.isEmpty() && gapNeeded) return null
            val body = textBefore.subSequence(0, textBefore.length - gap.length)
            if (!body.endsWith(word, ignoreCase = true)) return null
            val head = body.subSequence(0, body.length - word.length)
            if (head.lastOrNull()?.let(::isWordChar) == true) return null
            if (this.start >= 0 && start >= 0 && this.start + word.length + gap.length != start) return null
            val pair = pairBefore?.takeIf { before ->
                val words = head.trimEnd()
                head.length > words.length && words.endsWith(before, ignoreCase = true) &&
                    words.getOrNull(words.length - before.length - 1)?.let(::isWordChar) != true
            }
            return if (taps == null && pair == null) null else Kept(word, taps, pair)
        }

        private fun isWordChar(c: Char) = DictFold.isWordChar(c) || c == '\'' || c == '’'
    }
}
