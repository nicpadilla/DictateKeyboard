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

import dev.patrickgold.florisboard.ime.editor.isInsideAddress
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.WordRun

/**
 * What the keyboard keeps to learn from the words it finishes (issue #318; keyboards project, phase 8): the last word
 * typed, for the pair it forms with the next one, and the last word that ended, with the pair it closed, until the
 * next word ends and shows whether the user kept it. One class for the keyboard and the development replay, so that the
 * replay learns by the keyboard's own rules.
 *
 * Every word is judged by whether learning was allowed where it ended (`mayLearn`): a word typed in an incognito
 * field teaches nothing, even when the next word ends after incognito was switched off.
 */
internal class LearningTracker {
    /** A word that ended, as word learning takes it at once: [origin] says if every letter came from a key press. */
    class Stood(val word: String, val origin: WordOrigin)

    /** What a word teaches once the next one has ended with it still standing: the pair [pairBefore] then [word]. */
    class Kept(val word: String, val pairBefore: String)

    /** The last word that ended, at [start], until the next word ends: with the pair it closed, if any. */
    private class Pending(val word: String, val start: Int, var pairBefore: String?)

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
    /** The parts typed so far and the word before them. Keep them out of the dictionary until the word ends. */
    private var beforeHyphen: Pending? = null

    /**
     * [word] ended, and stands as written: no correction was taken. [textBefore] is the field before it, [wasTyped]
     * whether every one of its characters came from a key press, and [mayLearn] whether learning is allowed here.
     * Returns what word learning takes now, or null for no word. The pair the word forms with the last one typed is
     * held with it until the next word ends ([wordEnded]); and it becomes the word the next one pairs with, when it
     * was typed where learning is allowed.
     */
    fun stood(
        word: String,
        textBefore: CharSequence,
        wasTyped: Boolean,
        mayLearn: Boolean,
        endingChar: Char? = null,
    ): Stood? {
        val first = beforeHyphen
        beforeHyphen = null
        if (word.isBlank() || endingChar == '\'' || endingChar == '’') {
            chainBroken()
            return null
        }
        val pairBefore = if (wasTyped && mayLearn) {
            lastTypedWord?.takeIf { textBefore.trimEnd().endsWith(it, ignoreCase = true) }
        } else {
            null
        }
        val here = pending?.takeIf { it.word == word }
        here?.pairBefore = pairBefore
        if (endingChar == '-' || textBefore.endsWith('-')) {
            // Each part has its own taps. Teach neither half of "rmo-com" before the
            // keyboard can revise it to "rom-com", nor a part of a paste or a private word.
            letGo()
            if (!wasTyped || !mayLearn || here == null || here.start < 0 ||
                word.length > WordRun.MAX_LENGTH || !word.all { it.isLetterOrDigit() } || isInsideAddress(textBefore)
            ) return null
            val whole = if (textBefore.endsWith('-')) {
                if (first == null || first.start + first.word.length + 1 != here.start ||
                    !textBefore.endsWith(first.word + "-") || first.word.length + 1 + word.length > WordRun.MAX_LENGTH
                ) return null
                Pending(first.word + "-" + word, first.start, first.pairBefore)
            } else here
            if (endingChar == '-') {
                beforeHyphen = whole
                return null
            }
            pending = whole
            lastTypedWord = whole.word
            return Stood(whole.word, WordOrigin.TYPED)
        }
        lastTypedWord = word.takeIf { wasTyped && mayLearn }
        return Stood(word, if (wasTyped) WordOrigin.TYPED else WordOrigin.OTHER)
    }

    /** Only a prefix typed in this field while learning was on can teach the spelling the user restored. */
    fun prefixForUndo(word: String, start: Int, textBeforeCursor: CharSequence, mayLearn: Boolean): CompoundPrefix? {
        val prefix = CompoundPrefix.before(textBeforeCursor, word) ?: return null
        val first = beforeHyphen
        return if (mayLearn && first != null && first.start + prefix.text.length == start &&
            prefix.text == first.word + "-"
        ) prefix.copy(mayLearn = true) else prefix
    }

    /** The word that ended was corrected, a correction was taken back, or a word deleted: no pair with the next one. */
    fun chainBroken() {
        lastTypedWord = null
        beforeHyphen = null
    }

    /**
     * [word] was taken from the strip in place of the word being typed, at [start] after [textBefore], with [previous]
     * the word in front of it ("" for none): it ends the word before, whose pair is returned when that one stood
     * ([wordEnded]); its own pair with [previous] is held until the next word ends; and the next word pairs with it.
     * Only where learning is allowed ([mayLearn]), and only with a [previous] that was itself typed or picked here: a
     * word dictated, pasted or there before teaches nothing, as [stood] has it.
     */
    fun picked(word: String, start: Int, textBefore: CharSequence, previous: String, mayLearn: Boolean): Kept? {
        beforeHyphen = null
        if (textBefore.endsWith('-')) {
            letGo()
            return null
        }
        val kept = pending?.keptBefore(textBefore, start)
        val pairBefore = previous.takeIf { mayLearn && it.isNotEmpty() && it.equals(lastTypedWord, ignoreCase = true) }
        pending = Pending(word, start, pairBefore)
        lastTypedWord = word.takeIf { mayLearn }
        return kept
    }

    /**
     * A word ended (phase 8): [word] at [start] after [textBefore], the field before it. Returns what the word that
     * ended before it teaches, when the user kept that one: it still stands right before this one as it was typed, at
     * its own place, and is not about to be revised ([revisingBefore], phase 6) — so it was not undone, restored,
     * deleted or revised before this word ended. Then holds this word until the next word end. A word before that is
     * about to be revised pairs with nothing either.
     */
    fun wordEnded(word: String, start: Int, textBefore: CharSequence, revisingBefore: Boolean): Kept? {
        if (word.isEmpty()) return null
        val kept = pending?.takeIf { !revisingBefore }?.keptBefore(textBefore, start)
        if (revisingBefore) chainBroken()
        pending = Pending(word, start, pairBefore = null)
        return kept
    }

    /**
     * The field is sent, finished or searched, after [textBefore] (phase 8): the last word that ended stands as sent,
     * and no next word will come to show it, so what it teaches is returned now, when it still stands at the end of
     * [textBefore], with nothing but marks and spaces after it.
     */
    fun sent(textBefore: CharSequence): Kept? {
        val last = pending
        letGo()
        return last?.keptBefore(textBefore, textBefore.length, gapNeeded = false)
    }

    /** The keyboard starts on a field or leaves one: the word waiting there is no longer judged (phase 8). */
    fun letGo() {
        pending = null
        chainBroken()
    }

    companion object {
        /**
         * What [Pending] teaches when it still stands right before a word that starts at [start] after [textBefore]:
         * the text ends in it, as a whole word, with nothing but marks and spaces after it — at least one where
         * [gapNeeded], as between two words — at its own place where both are known; and the first word of its
         * pair right before it, with only spaces between. Null when either no longer stands, or there is no pair.
         */
        private fun Pending.keptBefore(textBefore: CharSequence, start: Int, gapNeeded: Boolean = true): Kept? {
            val before = pairBefore ?: return null
            val gap = textBefore.takeLastWhile { !isWordChar(it) }
            if (gap.isEmpty() && gapNeeded) return null
            val body = textBefore.subSequence(0, textBefore.length - gap.length)
            if (!body.endsWith(word, ignoreCase = true)) return null
            val head = body.subSequence(0, body.length - word.length)
            if (head.lastOrNull()?.let(::isWordChar) == true) return null
            if (this.start >= 0 && start >= 0 && this.start + word.length + gap.length != start) return null
            // Indentation does not connect the first word of a line to the last one above it.
            val words = head.trimEnd { it.isWhitespace() && it != '\n' && it != '\r' }
            val isPair = head.length > words.length && words.endsWith(before, ignoreCase = true) &&
                words.getOrNull(words.length - before.length - 1)?.let(::isWordChar) != true
            return if (isPair) Kept(word, before) else null
        }

        private fun isWordChar(c: Char) = DictFold.isWordChar(c) || c == '\'' || c == '’'
    }
}
