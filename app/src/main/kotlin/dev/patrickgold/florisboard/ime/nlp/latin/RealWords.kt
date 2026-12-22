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
 * Real-word typos (keyboards project, phase 6): a slip that spells another word of the list, `hone` for `home` after
 * "I just got". The typed word is known, so nothing else in the corrector looks at it, and every word typed right is
 * now something it could be changed from: what decides is how much the words around it favour the other word.
 *
 * Measured offline on the shipped pair and triple tables with phase 3's context score, over the development cases,
 * correct web text and the same text typed with noisy taps:
 *  - **at Space**, from the words before alone, every margin cost a damaged word for every one to three fixes, most of
 *    them short words where the words before do not decide (`on`/`in`, `or`/`of`, `our`/`your`). So at Space the other
 *    word only leads the strip ([leadAtSpace]);
 *  - **once the next word is finished**, the words before and the next word together made about sixteen fixes for each
 *    damaged word ([revision]): Gboard's way of correcting a word after the next one ("a while lot" → "a whole lot").
 *
 * Pure functions over the list and a context score, so the replay and the tests run exactly what the keyboard runs.
 */
internal object RealWords {

    /**
     * The words [folded] may be a slip of: one typing slip away ([CorrectionReaders.isTypingSlip]), as frequent as
     * [CorrectionReaders.Tuning.realWordMinFreq] or more, written by the list in lower case ([isLowerCaseWord]: no
     * name), not [folded] with an ending added or taken off ([isEnding]), and no swear word
     * ([AutoCommitGate.isTaboo]: `duck` is never revised into one). Sorted, so a tie always goes the same way.
     *
     * Unless [CorrectionReaders.Tuning.realWordFirstLetter] allows it, no partner adds or drops the first letter
     * ([isFirstLetter]): `or` and `for`, `our` and `your`, `earned` and `learned` are each a word on their own far
     * more often than one is the other slipped.
     *
     * None for a word shorter than [CorrectionReaders.Tuning.realWordMinLength], for one rarer than
     * [CorrectionReaders.Tuning.realWordTypedMinFreq] — `rime` and `nave` are more often meant than slipped into,
     * while `hone` is common enough to be a slip of `home` — and for a chat spelling ([CHAT_SPELLINGS]).
     */
    fun partners(
        folded: String,
        freq: Map<String, Int>,
        isLowerCaseWord: (String) -> Boolean,
        alphabet: Set<Char>,
        sqDistance: (Char, Char) -> Float?,
        tuning: CorrectionReaders.Tuning,
    ): List<String> {
        if (folded.length < tuning.realWordMinLength || (freq[folded] ?: 0) < tuning.realWordTypedMinFreq ||
            folded in CHAT_SPELLINGS
        ) {
            return emptyList()
        }
        return EditDistance.edits1(folded, alphabet).filter { cand ->
            cand != folded && (freq[cand] ?: 0) >= tuning.realWordMinFreq && isLowerCaseWord(cand) &&
                !isEnding(folded, cand) && !AutoCommitGate.isTaboo(cand) &&
                (tuning.realWordFirstLetter || !isFirstLetter(folded, cand)) &&
                CorrectionReaders.isTypingSlip(folded, cand, sqDistance)
        }.sorted()
    }

    /** Whether one of [a] and [b] is the other with a letter added in front: `or` and `for`, `knot` and `not`. */
    fun isFirstLetter(a: String, b: String): Boolean = a.drop(1) == b || b.drop(1) == a

    /**
     * Whether one of [a] and [b] is the other with `s`, `d` or `r` added: `case` and `cases`, `care` and `cared`,
     * `nice` and `nicer`. Left out of the partners because the words around a word tell its singular from its plural
     * badly: offline, such pairs made up a third of the damage the next word did not prevent.
     */
    fun isEnding(a: String, b: String): Boolean {
        val (short, long) = if (a.length < b.length) a to b else b to a
        return long.length == short.length + 1 && long.startsWith(short) && long.last() in ENDINGS
    }

    /** The partner the strip offers first, with its lead over the typed word in nats; see [leadAtSpace]. */
    class Lead(val word: String, val margin: Double)

    /**
     * The partner the words before favour over [typed] by [CorrectionReaders.Tuning.realWordStrip] nats or more of
     * [before], phase 3's context score after them, or null when none does. The strip offers it first, and Space leaves
     * the typed word: the words before alone damaged too much to change it there.
     *
     * The partner must lead the other words the strip offers, [rivals], by as much: the strip is asked at every key
     * press, and the letters typed so far are far more often the start of a longer word it offers already (`yo` of
     * `you` after "Thank") than a slip (`yo` for `to`).
     */
    fun leadAtSpace(
        typed: String,
        partners: List<String>,
        before: (String) -> Double,
        tuning: CorrectionReaders.Tuning,
        rivals: List<String> = emptyList(),
    ): Lead? {
        val own = before(typed)
        val scores = partners.map { it to before(it) }
        // Most often no partner leads even the typed word by enough: then the strip's words need no weighing.
        if (scores.none { (_, score) -> score - own > 0.0 && score - own >= tuning.realWordStrip }) return null
        var best: Lead? = null
        for ((partner, score) in scores) {
            val strongest = rivals.filter { it != partner && it != typed }.maxOfOrNull(before) ?: own
            val margin = score - maxOf(own, strongest)
            if (best == null || margin > best.margin) best = Lead(partner, margin)
        }
        return best?.takeIf { it.margin > 0.0 && it.margin >= tuning.realWordStrip }
    }

    /** The partner a revision writes, with how far the words before and the next word each favour it, in nats. */
    class Choice(val word: String, val before: Double, val after: Double)

    /**
     * The partner [typed] is changed into once the next word is finished, or null.
     *
     * Each partner is weighed by how far it leads the typed word on both sides: the words before ([before], the
     * context score of a word after them) and the next word ([after], the context score of the next word after a
     * candidate and the word before it). The one with the most in all is taken only when both sides agree: the words
     * before by [CorrectionReaders.Tuning.realWordBefore] or more, the next word by
     * [CorrectionReaders.Tuning.realWordAfter] or more (and both together by [CorrectionReaders.Tuning.realWordTotal]).
     * Asking both sides, rather than for a sum alone, is what kept the damage low: "hiking on Sunday" has the words
     * before strongly for `in`, and the next word as strongly against it.
     */
    fun revision(
        typed: String,
        partners: List<String>,
        before: (String) -> Double,
        after: (String) -> Double,
        tuning: CorrectionReaders.Tuning,
    ): Choice? {
        if (partners.isEmpty()) return null
        val ownBefore = before(typed)
        val ownAfter = after(typed)
        var best: Choice? = null
        for (partner in partners) {
            val choice = Choice(partner, before(partner) - ownBefore, after(partner) - ownAfter)
            if (best == null || choice.before + choice.after > best.before + best.after) best = choice
        }
        return best?.takeIf {
            it.before > 0.0 && it.before >= tuning.realWordBefore && it.after >= tuning.realWordAfter &&
                it.before + it.after >= tuning.realWordTotal
        }
    }

    private const val ENDINGS = "sdr"

    /**
     * Whether [folded] is a spelling of chat, written that way on purpose ([CHAT_SPELLINGS]): never revised into
     * another word, nor (keyboards project, phase 7) read as two words typed as one (`tryna`, `shoulda`).
     */
    fun isChatSpelling(folded: String): Boolean = folded in CHAT_SPELLINGS

    /**
     * Spellings of chat, written that way on purpose (`ur` for "your", `thx`, `idk`): never read as a slip of the word
     * one key away (`ur` → `our`). Short and obvious on purpose; the words shorter than
     * [CorrectionReaders.Tuning.realWordMinLength] are listed too, so the list says what it means on its own.
     */
    private val CHAT_SPELLINGS = setOf(
        "b", "bc", "bout", "brb", "btw", "c", "cos", "coulda", "cuz", "dat", "dis", "dunno", "em", "fr", "gonna",
        "gotta", "idk", "im", "imo", "ive", "jk", "k", "kinda", "kk", "lmao", "lol", "lotta", "n", "nah", "ngl", "np",
        "nvm", "omg", "omw", "outta", "pls", "plz", "ppl", "r", "rn", "shoulda", "sorta", "tbh", "til", "tho", "thru",
        "thx", "tryna", "ttyl", "ty", "u", "ur", "wanna", "wat", "woulda", "y", "ya", "yea", "yr",
    )
}
