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
 * Why a word was changed or left as typed, for the phone trial's typing log (`TrialLog`): what each of the rules made
 * of the last few words, noted as they decide and looked up once the word has ended.
 *
 * Filed under the word itself, as the corrector is asked for it, because the strip is worked out again at every letter,
 * and an answer for `hpm` may come in while the one for `hpme` is being made. Kept in memory for the last few words
 * only. Written by the suggestions' threads, read by the log's, hence the synchronization.
 */
internal object TrialReasons {
    /** How many words are kept, and how many of the readings of one. */
    private const val WORDS = 24
    private const val READINGS = 3

    /** How much of the text in front of a word tells one place from another: a field is read only so far back. */
    private const val PLACE = 40

    // What a change was made by, where neither the table nor the numbers below say it (`src` in [TrialEvents]).
    /** The English corrector, for a word the list lacks. */
    const val DECISION = "decision"

    /** The letters beside a plain one that a language is spelled with: `Madchen`, `hote`. */
    const val ACCENT = "accent"
    const val APOSTROPHE = "apostrophe"

    /** The corrector of every other language, by where the taps landed or by the letters alone. */
    const val TOUCH = "touch"
    const val SPELLING = "spelling"

    /** Another word than the contraction the letters are but for its apostrophe: `im` as "in". */
    const val RATHER = "rather"

    /** One word of the list for another, by the sum of [ListedSlips], and by the words it is mixed up with. */
    const val SLIP = "slip"
    const val MIX_UP = "mixup"

    /** A pair with an apostrophe, and the capital of the first word of a name of two. */
    const val PAIR = "pair"
    const val NAME = "name"

    // What kept a word as it was typed.
    const val IN_CODE = "code"
    const val IN_ANOTHER_LANGUAGE = "language"
    const val TOKEN = "token"
    const val NAME_IN_SENTENCE = "name"
    const val OWN_WORD = "own"

    /** Only the next word decides, and what the user wrote before says that this word was meant. */
    const val WAITS = "waits"
    const val MEANT = "meant"

    /** On in the build that keeps the log, and in its tests. */
    @Volatile
    var isOn: Boolean = BuildConfig.TRIAL_LOG

    /** A word the typed one may have been meant to be, and what speaks for it ([Reading.odds]). */
    class Weighed(val word: String, val odds: Double)

    /** What English's corrector made of a word the list lacks ([CorrectionDecision.Outcome]). */
    class Decided(
        val lead: String?,
        val path: AutoCommitGate.Path?,
        /** How far the lead was ahead of everything else, and how far it had to be. */
        val confidence: Double,
        val bar: Double,
        /** It is a word Space never writes unasked. */
        val isBarred: Boolean,
        val hasContext: Boolean,
        /** What spoke for the word as it was typed, and for the likeliest of the others. */
        val asTyped: Double,
        val readings: List<Weighed>,
        /** Space may write the lead, as far as the corrector goes. */
        val isTaken: Boolean,
        /** A close typo for which the strip can offer a swear word only on a tap. */
        val tapOnly: String? = null,
    )

    /**
     * What a word of the list was most likely a slip of ([ListedSlips]), by how much, and by how much it had to be. The
     * pairs with an apostrophe (`were`, `we're`) are decided by tables of their own, which give no number.
     */
    class Slip(val word: String, val nats: Double, val limit: Double, val isTaken: Boolean) {
        val isPair: Boolean get() = nats.isInfinite()
    }

    /**
     * What a word was changed for once the next one had ended, and by whom ([by]): how far that led it and how far it
     * had to, NaN where no number decides.
     */
    class Revised(val by: String, val nats: Double, val limit: Double)

    /** All that was noted about one word after the text [place] is made of; null and false where nothing was said. */
    class Reasons(private val place: Int) {
        @Volatile var table: String? = null
        @Volatile var decided: Decided? = null
        @Volatile var slip: Slip? = null

        /** The user took a change of this word back once, so it is left alone. */
        @Volatile var isTakenBackBefore = false

        /** What the rules had marked for Space in the end. The keyboard may still leave the word. */
        @Volatile var marked: String? = null

        /** Why the word was left, by whichever rule. */
        @Volatile var kept: Set<String> = emptySet()

        /** Which rule would write a word, by that word in small letters. */
        @Volatile private var rules: Map<String, String> = emptyMap()

        /** The rule that would write [text], or null. */
        fun ruleOf(text: String): String? = rules[keyOf(text).lowercase()]

        internal fun addRule(text: String, by: String) {
            rules = rules + (keyOf(text).lowercase() to by)
        }

        internal fun isAt(place: Int) = this.place == place
    }

    private class Recent<T : Any> : LinkedHashMap<String, T>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, T>) = size > WORDS
    }

    private val words = Recent<Reasons>()
    private val revisions = Recent<Revised>()

    /**
     * The strip for [word] after [before] is about to be worked out. What was noted of it stays where that is only done
     * once more, as the editor reports a key back: the space may end the word before this time has come to an answer.
     */
    fun begin(word: String, before: CharSequence) {
        val place = placeOf(before)
        synchronized(words) {
            if (words[keyOf(word)]?.isAt(place) != true) words[keyOf(word)] = Reasons(place)
        }
    }

    private fun placeOf(before: CharSequence) = before.takeLast(PLACE).toString().replace('’', '\'').hashCode()

    /** [text] would be written for [word] by the rule [by]. */
    fun rule(word: String, text: CharSequence, by: String) = note(word) { addRule(text.toString(), by) }

    /** What Space is to write for [word], or null where it leaves it. */
    fun marked(word: String, text: CharSequence?) = note(word) { marked = text?.toString() }

    /** [word] is left as it is, because of [why]; null for no reason. */
    fun kept(word: String, why: String?) = note(word) { if (why != null) kept = kept + why }

    fun table(word: String, fix: String) = note(word) {
        table = fix
        marked = fix
    }

    fun decided(word: String, outcome: CorrectionDecision.Outcome, strength: AutoCorrectStrength, isTaken: Boolean) {
        val decision = outcome.decision
        val seen = Decided(
            lead = decision?.lead,
            path = decision?.path,
            confidence = decision?.confidence ?: Double.NaN,
            bar = CorrectionOdds.bar(strength),
            isBarred = decision?.isBarred == true,
            hasContext = outcome.typed.hasContext,
            asTyped = outcome.asTyped,
            readings = outcome.readings.filter { it.isPossible }.take(READINGS).map { Weighed(it.text, it.odds) },
            isTaken = isTaken,
            tapOnly = outcome.offered?.text,
        )
        note(word) { decided = seen }
    }

    fun slip(word: String, slip: String, nats: Double, strength: AutoCorrectStrength, isTaken: Boolean) =
        note(word) { this.slip = Slip(slip, nats, ListedSlips.limit(strength, word), isTaken) }

    fun takenBackBefore(word: String) = note(word) { isTakenBackBefore = true }

    /** [typed] is to be [revised] once the word after it ends, by a lead of [nats] where it had to be [limit]. */
    fun revision(
        typed: String,
        revised: String,
        by: String,
        nats: Double = Double.NaN,
        limit: Double = Double.NaN,
    ) = synchronized(revisions) { revisions[pairOf(typed, revised)] = Revised(by, nats, limit) }

    /**
     * What was noted about [word] after [before], and nothing that was noted about it elsewhere. The corrector may have
     * been asked for it in small letters, where it is in capitals among others.
     */
    fun of(word: String, before: CharSequence): Reasons? {
        val place = placeOf(before)
        val key = keyOf(word)
        return synchronized(words) { listOf(key, key.lowercase()).firstNotNullOfOrNull { at(it, place) } }
    }

    private fun at(key: String, place: Int) = words[key]?.takeIf { it.isAt(place) }

    /** Why [typed] was [revised]. */
    fun ofRevision(typed: String, revised: String): Revised? =
        synchronized(revisions) { revisions[pairOf(typed, revised)] }

    /** Another field: nothing of the last one is kept. */
    fun clear() {
        synchronized(words) { words.clear() }
        synchronized(revisions) { revisions.clear() }
    }

    private inline fun note(word: String, what: Reasons.() -> Unit) = synchronized(words) {
        words[keyOf(word)]?.what()
        Unit
    }

    /** As the corrector is asked: a curly apostrophe is a straight one. */
    private fun keyOf(word: String): String = word.replace('’', '\'')

    private fun pairOf(typed: String, revised: String): String = "${keyOf(typed)}>${keyOf(revised)}".lowercase()
}
