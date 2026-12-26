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
import dev.patrickgold.florisboard.ime.nlp.latin.MixUps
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
 *    one stray backspace must not switch a capital off for good. Nor is a change that turns on the sentence and not
 *    on the word ([turnsOnSentence], [isAccentsOnly]): who meant `were` and not `we're` here, or `ze` and not `że`,
 *    may well mean the other in the next message.
 *
 * A pair is matched without regard to case, because `Monzo` taken back at the start of a sentence is the same
 * refusal as `monzo` in the middle of one. Except where the change *was* the case: folded, taking back `may`→`May`
 * would also refuse `May`→`may`, so a change of case alone is matched exactly. All but a big first letter where
 * capitals were added: at the start of a sentence the keyboard set that itself, and who refused `NASA` for `nasa` is
 * not asked again about `Nasa`.
 */
internal class UndoneCorrections {
    private val session = ConcurrentHashMap.newKeySet<String>()
    private val field = ConcurrentHashMap.newKeySet<String>()
    // A delayed snapshot of the database must not undo a later tap on the correction.
    private val accepted = HashSet<String>()

    @Volatile
    private var stored: Set<String> = emptySet()

    /**
     * Remembers that changing [typed] into [corrected] was taken back in [lang]: for the session where learning is
     * allowed ([learningAllowed]), otherwise for this field only. True when the pair should also be stored, which
     * a change of case alone never is, nor one that turns on the sentence ([turnsOnSentence], [isAccentsOnly]).
     */
    @Synchronized
    fun note(lang: String, typed: String, corrected: String, learningAllowed: Boolean): Boolean {
        val key = keyOf(lang, typed, corrected) ?: return false
        if (!learningAllowed) {
            field.add(key)
            return false
        }
        accepted.remove(key)
        session.add(key)
        return !typed.equals(corrected, ignoreCase = true) && !turnsOnSentence(lang, typed, corrected) &&
            !isAccentsOnly(lang, typed, corrected)
    }

    /** Replaces what was read from the store with [pairs], each as (language, typed, corrected). */
    @Synchronized
    fun replaceStored(pairs: Iterable<Triple<String, String, String>>) {
        stored = pairs.mapNotNullTo(HashSet()) { (lang, typed, corrected) ->
            keyOf(lang, typed, corrected)?.takeUnless { it in accepted }
        }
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
     * Whether any change of [typed] into another word was taken back in [lang], wherever [contains] looks. A change is
     * only noted where the word put back then stood, so the word was meant, and becomes no third one either, at Space
     * or once the next word is typed: `thr`, kept from `the`, is not to be `three` because its taps landed elsewhere
     * the next time.
     */
    fun tookBack(lang: String, typed: String, withStored: Boolean): Boolean =
        tookBack(lang, typed, withStored, proposed = null)

    /** Rejecting "they're" for "their" does not reject "there" for it in "are their any". */
    fun tookBack(lang: String, typed: String, withStored: Boolean, proposed: String?): Boolean {
        val word = straight(typed).lowercase()
        val prefix = "$lang\u0000$word\u0000"
        fun Set<String>.hold() = any { key ->
            if (!key.startsWith(prefix) || key.endsWith("\u0000$word", ignoreCase = true)) return@any false
            if (lang != "en" || proposed == null) return@any true
            val previous = key.substring(prefix.length)
            val next = straight(proposed).lowercase()
            previous == next || !MixUps.isMixUp(word, previous) || !MixUps.isMixUp(word, next)
        }
        return session.hold() || field.hold() || (withStored && stored.hold())
    }

    /**
     * Lets go of the pair everywhere it is held, the copy read from the store included: the user picked that very
     * correction from the strip, so it was wanted after all. True when it was held, and the store should forget it
     * too. Where learning is off, only the current field can change and nothing goes to disk.
     */
    @Synchronized
    fun forget(lang: String, typed: String, corrected: String, learningAllowed: Boolean = true): Boolean {
        val key = keyOf(lang, typed, corrected) ?: return false
        val inField = field.remove(key)
        if (!learningAllowed) return false
        val inSession = session.remove(key)
        val inStore = key in stored
        if (inSession || inStore) accepted.add(key)
        if (inStore) stored = stored - key
        return inSession || inField || inStore
    }

    /** A tap on a once rejected fix gives that exact change precedence for the rest of this session. */
    @Synchronized
    fun pickedAfterUndo(lang: String, typed: String): String? {
        if (accepted.isEmpty()) return null
        val word = straight(typed).lowercase()
        val prefix = "$lang\u0000$word\u0000"
        return accepted.singleOrNull { it.startsWith(prefix) }?.substring(prefix.length)
            ?.takeUnless { it.equals(word, ignoreCase = true) }
    }

    /**
     * Lets go of every change of [typed] in [lang], wherever it is held: the user had the keyboard forget the word, so
     * it is not known to be meant any more, and a slip kept by mistake is put right again.
     */
    fun forgetTyped(lang: String, typed: String) = forgetKeys(lang, setOf(typedKey(lang, typed)))

    /** Forget all selected spellings in one pass over each set. */
    @Synchronized
    fun forgetKeys(lang: String, keys: Set<String>) {
        fun isOfWord(key: String): Boolean {
            val (keyLang, keyTyped) = key.split('\u0000')
            return keyLang == lang && typedKey(lang, keyTyped) in keys
        }
        session.removeIf(::isOfWord)
        field.removeIf(::isOfWord)
        accepted.removeAll(::isOfWord)
        stored = stored.filterNotTo(HashSet(), ::isOfWord)
    }

    /** The field's input ended: what was taken back where nothing may be learned goes with it. */
    fun endField() {
        field.clear()
    }

    /** Forgets everything, as "Forget everything" in the settings and a restore that replaces the store ask. */
    @Synchronized
    fun clear() {
        session.clear()
        field.clear()
        accepted.clear()
        stored = emptySet()
    }

    /** A refusal of "long-trem" applies there, without blocking "short-trem" or a word typed on its own. */
    fun containsAtCursor(
        lang: String,
        typed: String,
        corrected: String,
        withStored: Boolean,
        textBeforeCursor: CharSequence,
    ): Boolean {
        if (contains(lang, typed, corrected, withStored)) return true
        val prefix = CompoundPrefix.before(textBeforeCursor, typed)?.text ?: return false
        return contains(lang, prefix + typed, prefix + corrected, withStored)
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
        textBeforeCursor: CharSequence = typed,
    ): List<SuggestionCandidate> {
        val autoCommit = candidates.firstOrNull { it.isEligibleForAutoCommit } ?: return candidates
        if (!containsAtCursor(lang, typed, autoCommit.text.toString(), withStored, textBeforeCursor)) return candidates
        return candidates.withoutAutoCommit()
    }

    companion object {
        /**
         * Whether [typed] and [corrected] are two English words the sentence decides between, so that one refusal says
         * nothing about the next: a mix-up (`then`→`than`, [MixUps]) or an apostrophe pair ([ApostrophePairs.PAIRS]),
         * in any case and with either apostrophe. Not `cant`, `wont` and `lets`, which hardly anybody writes for what
         * they are as words: who takes `can't` back writes `cant`, and is not to say so again every day. Picking
         * `can't` from the strip lifts it ([forget]).
         */
        internal fun turnsOnSentence(lang: String, typed: String, corrected: String): Boolean {
            val word = straight(typed).lowercase()
            val change = corrected.lowercase().replace('’', '\'')
            return lang == "en" && (MixUps.isMixUp(word, change) ||
                word !in WRITTEN_WITHOUT_APOSTROPHE && ApostrophePairs.PAIRS[word] == change)
        }

        private val WRITTEN_WITHOUT_APOSTROPHE = setOf("cant", "wont", "lets")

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
            val from = straight(typed)
            val to = straight(corrected)
            return if (from.equals(to, ignoreCase = true)) {
                val asMeant = if (to.any { it.isUpperCase() }) from.replaceFirstChar { it.lowercaseChar() } else from
                "$lang\u0000$asMeant\u0000$to"
            } else {
                "$lang\u0000${from.lowercase()}\u0000${to.lowercase()}"
            }
        }

        /** Match the spelling the same way the learned dictionary does, with either apostrophe. */
        internal fun typedKey(lang: String, word: String): String = DictFold.foldKey(lang, straight(word))

        /** `dodn’t` is the word `dodn't` is. The English corrector, which asks here, reads the straight one only. */
        private fun straight(word: String): String = word.replace('’', '\'')
    }
}
