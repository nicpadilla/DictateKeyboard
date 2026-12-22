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

import dev.patrickgold.florisboard.ime.nlp.latin.ApostrophePairs
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import java.util.concurrent.ConcurrentHashMap

/**
 * The silent changes the user took back, so that Space does not make them again (keyboards phase 4b).
 *
 * A backspace right after a correction, or a tap on the typed word the strip offers back, is the plainest thing
 * a user can say about it: *not that* — once the word it put back has stood, which the keyboard decides before it
 * notes anything here. The typed word has always been counted as evidence for itself
 * (`WordLearningGate.REJECTION_WEIGHT`), but that only protects it once it is promoted, sightings later, and in a
 * field that asks for no learning never. Until then the same correction came back every time the word was typed
 * again: the emulator check found `yurt`→`hurt`, `Monzo`→`Mono`, `Strava`→`Strata` and `wend`→`end` made again
 * after every undo.
 *
 * Three parts, kept by different rules ([note]):
 *  - **this field's:** taken back where nothing may be learned — an incognito field, one that asks for no
 *    learning, learning switched off — and forgotten when that field's input ends ([endField]);
 *  - **this session's:** taken back where learning is allowed, for as long as the keyboard runs;
 *  - **stored:** what the store holds from earlier sessions ([replaceStored]), which counts only while learning
 *    is on, the rule the learned words follow. A change of case alone (`i`→`I`, `may`→`May`) is never stored:
 *    one stray backspace must not switch a capital off for good. Nor is an apostrophe the pairs put back
 *    (`were`→`we're`, keyboards project, apostrophe pairs): one stray restore must not switch off for good a fix as
 *    common as these ten. Nor are accents put on (`ze`→`że`): which word is meant is a matter of the sentence.
 *
 * A pair is matched without regard to case, because `Monzo` taken back at the start of a sentence is the same
 * refusal as `monzo` in the middle of one. Except where the change *was* the case: folded, taking back `may`→`May`
 * would also refuse `May`→`may`, so a change of case alone is matched exactly.
 */
internal class UndoneCorrections {
    private val session = ConcurrentHashMap.newKeySet<String>()
    private val field = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var stored: Set<String> = emptySet()

    /**
     * Remembers that changing [typed] into [corrected] was taken back in [lang]: for the session where learning is
     * allowed ([learningAllowed]), otherwise for this field only. True when the pair should also be stored, which
     * a change of case alone never is, nor an apostrophe pair's change ([isApostrophePair]) or one of accents alone
     * ([isAccentsOnly]).
     */
    fun note(lang: String, typed: String, corrected: String, learningAllowed: Boolean): Boolean {
        val key = keyOf(lang, typed, corrected) ?: return false
        if (!learningAllowed) {
            field.add(key)
            return false
        }
        session.add(key)
        return !typed.equals(corrected, ignoreCase = true) && !isApostrophePair(lang, typed, corrected) &&
            !isAccentsOnly(lang, typed, corrected)
    }

    /** Replaces what was read from the store with [pairs], each as (language, typed, corrected). */
    fun replaceStored(pairs: Iterable<Triple<String, String, String>>) {
        stored = pairs.mapNotNullTo(HashSet()) { (lang, typed, corrected) -> keyOf(lang, typed, corrected) }
    }

    /**
     * Whether changing [typed] into [corrected] was taken back in [lang]: in this field, this session, or — when
     * [withStored], learning being on — an earlier one.
     */
    fun contains(lang: String, typed: String, corrected: String, withStored: Boolean): Boolean {
        val key = keyOf(lang, typed, corrected) ?: return false
        return key in session || key in field || (withStored && key in stored)
    }

    /**
     * Lets go of the pair everywhere it is held, the copy read from the store included: the user picked that very
     * correction from the strip, so it was wanted after all. True when it was held, and the store should forget it
     * too.
     */
    fun forget(lang: String, typed: String, corrected: String): Boolean {
        val key = keyOf(lang, typed, corrected) ?: return false
        val inSession = session.remove(key)
        val inField = field.remove(key)
        val inStore = key in stored
        if (inStore) stored = stored - key
        return inSession || inField || inStore
    }

    /** The field's input ended: what was taken back where nothing may be learned goes with it. */
    fun endField() {
        field.clear()
    }

    /** Forgets everything, as "Forget everything" in the settings and a restore that replaces the store ask. */
    fun clear() {
        session.clear()
        field.clear()
        stored = emptySet()
    }

    /**
     * [candidates] for [typed] with the auto-commit mark taken off when what it marks was taken back, so that the
     * strip does not show in bold a change Space is not going to make. The word itself stays on offer, and any
     * other list comes back as it was.
     */
    fun withoutUndoneAutoCommit(
        candidates: List<SuggestionCandidate>,
        lang: String,
        typed: String,
        withStored: Boolean,
    ): List<SuggestionCandidate> {
        val autoCommit = candidates.firstOrNull { it.isEligibleForAutoCommit } ?: return candidates
        if (!contains(lang, typed, autoCommit.text.toString(), withStored)) return candidates
        return candidates.map {
            if (it.isEligibleForAutoCommit && it is WordSuggestionCandidate) it.copy(isEligibleForAutoCommit = false) else it
        }
    }

    companion object {
        /**
         * Whether changing [typed] into [corrected] in [lang] put back one of the apostrophe pairs' apostrophes:
         * English `were`→`we're` and the other nine ([ApostrophePairs.PAIRS]), in any case and with either apostrophe.
         */
        internal fun isApostrophePair(lang: String, typed: String, corrected: String): Boolean =
            lang == "en" && ApostrophePairs.PAIRS[typed.lowercase()] == corrected.lowercase().replace('’', '\'')

        /**
         * Whether changing [typed] into [corrected] only put accents on, in a language whose dictionary is read without
         * them (Polish `ze`→`że`, French `a`→`à`). Which of the two is meant turns on the words around it, so one
         * refusal says nothing about the next sentence.
         */
        internal fun isAccentsOnly(lang: String, typed: String, corrected: String): Boolean =
            DictFold.foldsAccents(lang) && DictFold.foldKey(lang, typed) == DictFold.foldKey(lang, corrected)

        /** What a pair is remembered by; see the class comment for the rule on case. Null for no change. */
        internal fun keyOf(lang: String, typed: String, corrected: String): String? {
            if (typed.isBlank() || corrected.isBlank() || typed == corrected) return null
            return if (typed.equals(corrected, ignoreCase = true)) {
                "$lang\u0000$typed\u0000$corrected"
            } else {
                "$lang\u0000${typed.lowercase()}\u0000${corrected.lowercase()}"
            }
        }
    }
}
