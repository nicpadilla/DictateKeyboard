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

import kotlin.math.abs
import kotlin.math.ln

/**
 * The words that are this user's own, as [CorrectionDecision] weighs them among the list's: names from the contacts,
 * words added by hand, and words picked up from what was typed.
 *
 * A list of their own rather than part of the dictionary's index: it changes with every word learned, and comparing the
 * typed word with some thousand of them takes less time than one step of the search through the dictionary.
 */
internal class OwnWords(entries: Collection<Entry>) {

    /**
     * One of them: its [key] as the list's keys are written, how the user spells it, and how often it is written on the
     * list's scale. [isProven] is false for a word seen twice only, which is offered and not written unasked: it may be
     * the same slip made twice.
     */
    class Entry(val key: String, val spelled: String, val freq: Int, val isProven: Boolean = true) {
        /** What it is compared by: `Muñoz` is typed as `Munoz` more often than not. */
        val plain: String = DictFold.foldAccents(key)
        val letters: Int = lettersOf(plain)

        /** Written with capitals inside, which nobody does by accident: `iPhone`, `McKenzie`. */
        val isMixedCase: Boolean = isMixedCase(spelled)

        /** How it is written for [typed], whose capital it takes where the user writes it without any. */
        fun writtenFor(typed: String): String =
            if (typed.first().isUpperCase() && spelled.none { it.isUpperCase() }) {
                spelled.replaceFirstChar { it.uppercaseChar() }
            } else {
                spelled
            }
    }

    private val byKey: Map<String, Entry> = entries.associateBy { it.key }
    private val all: Array<Entry> = byKey.values.toTypedArray()

    /** The entry whose key [key] is. */
    operator fun get(key: String): Entry? = byKey[key]

    /**
     * Those that two slips could make [typed], folded, of: no more than two letters longer or shorter, and at most two
     * letters on either side that the other has not. What is left is for [SlipEvidence] to judge.
     */
    fun near(typed: String): List<Entry> {
        if (all.isEmpty()) return emptyList()
        val plain = DictFold.foldAccents(typed)
        val letters = lettersOf(plain)
        return all.filter { entry ->
            abs(entry.plain.length - plain.length) <= 2 &&
                Integer.bitCount(entry.letters and letters.inv()) <= 2 &&
                Integer.bitCount(letters and entry.letters.inv()) <= 2
        }
    }

    /**
     * Whether [word], whose key is [key], is another form of one of them: `configmap` beside `configmaps`,
     * `dockerized` beside `dockerize`. Who writes the one means the other when typing it, and it is a slip of nothing.
     *
     * Of a word with a capital only what a noun can have counts, and a shorter form only with a capital too: with a
     * Marie and a Lambrechts in the contacts, `maried` and `lambrecht` are still slips.
     */
    fun holdFormOf(word: String, key: String): Boolean {
        val isCapitalised = word.any { it.isUpperCase() }
        return formsOf(key).any { form ->
            val own = byKey[form]?.takeIf { it.isProven } ?: return@any false
            own.spelled == own.key ||
                (isCapitalised || form.length < key.length) && form in formsOf(key, NOUN_ENDINGS)
        }
    }

    /** Whether one of them goes on where [typed], folded, ends. */
    fun anyLongerThan(typed: String): Boolean = all.any { it.key.length > typed.length && it.key.startsWith(typed) }

    companion object {
        val NONE = OwnWords(emptyList())

        /**
         * The frequency of a word added by hand or from the contacts, of which nobody knows how often it is written.
         */
        const val ADDED_FREQ = 200

        /** Shorter ones are too close to too much. */
        private const val MIN_LENGTH = 3

        /**
         * The own words among what the user's dictionary and the learned words hold.
         *
         * @param added key and spelling of each word of the user's dictionary, the contacts among them
         * @param learned spelling and score of each learned word the strip may offer
         * @param fold turns a spelling into its key
         */
        fun of(
            added: List<Pair<String, String>>,
            learned: List<Pair<String, Double>>,
            fold: (String) -> String,
        ): OwnWords {
            val entries = LinkedHashMap<String, Entry>()
            for ((word, score) in learned) {
                if (!isWord(word)) continue
                val key = fold(word)
                entries[key] = Entry(
                    key, word, learnedFreq(score),
                    isProven = score >= WordLearningGate.scoreFloorFor(WordLearningGate.SIGHTINGS_FOR_PROMOTION),
                )
            }
            for ((key, word) in added) {
                if (isWord(word)) entries[key] = Entry(key, word, entries[key]?.freq ?: ADDED_FREQ)
            }
            return if (entries.isEmpty()) NONE else OwnWords(entries.values)
        }

        /** Not an address, a phrase or a code, which the same places hold and nobody mistypes into a word. */
        private fun isWord(word: String): Boolean =
            word.length >= MIN_LENGTH && word.all { DictFold.isWordChar(it) || it == '\'' || it == '’' || it == '-' }

        /**
         * The list's scale rises by about 17 where a word is written e times as often, and so this does with sightings.
         */
        private fun learnedFreq(sightings: Double): Int =
            (197 + 17 * ln(maxOf(sightings, 1.0) / 2)).toInt().coerceIn(CorrectionOdds.RARE_BELOW, 240)

        /**
         * Whether [typed] is [word] with a slip in it although it has capitals inside, as a token does that is written
         * so on purpose: letters alone, and the capitals of [word] but for one that slipped too. `iPhoen` is `iPhone`
         * and `OoenAI` is `OpenAI`; `MRAM`, `iPh0ne` and a name of other capitals are what they are. Of an abbreviation
         * only the small `s` at its end may have slipped: `LLMa` is `LLMs`, and `TPUs` are not `GPUs`.
         */
        fun hasCapitalsOf(word: String, typed: String): Boolean {
            if (isAbbreviations(word)) {
                return typed.length == word.length && typed.dropLast(1) == word.dropLast(1) &&
                    typed.last().isLowerCase()
            }
            if (!isMixedCase(typed) || !isMixedCase(word)) return false
            val capitals = typed.filter { it.isUpperCase() }
            val meant = word.filter { it.isUpperCase() }
            return abs(capitals.length - meant.length) + capitals.zip(meant).count { (a, b) -> a != b } <= 1
        }

        /**
         * Whether one of the two is a name in `Mac` and the other one in `Mc`. MacAllister and McAllister are two
         * people, and no finger slips from the one to the other.
         */
        fun areOtherNames(one: String, other: String): Boolean =
            MAC.containsMatchIn(one) && MC.containsMatchIn(other) ||
                MC.containsMatchIn(one) && MAC.containsMatchIn(other)

        private val MAC = Regex("^Mac(?=\\p{Lu})")
        private val MC = Regex("^Mc(?=\\p{Lu})")

        /** What the capitals inside [word] part it into: `get` and `Value`, `JSON` and `File`. */
        fun partsOf(word: String): List<String> = PART.findAll(word).map { it.value }.toList()

        private val PART = Regex("\\p{Lu}?\\p{Ll}+|\\p{Lu}+(?!\\p{Ll})")

        private val NOUN_ENDINGS = listOf("", "s", "es", "'s")
        private val ENDINGS = NOUN_ENDINGS + listOf("d", "ed")
        private val SIBILANTS = listOf("s", "x", "z", "ch", "sh", "o")

        /**
         * Whether [ending] can follow [stem]: a word in s takes no other, one takes `es` for its sound alone, and only
         * one in e takes a bare d.
         */
        private fun canTake(stem: String, ending: String): Boolean = stem.length >= MIN_LENGTH && when (ending) {
            "s" -> !stem.endsWith('s')
            "es" -> SIBILANTS.any { stem.endsWith(it) }
            "d" -> stem.endsWith('e')
            else -> true
        }

        /**
         * The other forms of the word that [key] is one of, going by its [endings] alone: there need not be such words.
         */
        fun formsOf(key: String, endings: List<String> = ENDINGS): Set<String> = endings
            .filter { key.endsWith(it) && canTake(key.removeSuffix(it), it) }.map { key.removeSuffix(it) }
            .flatMap { stem -> endings.filter { canTake(stem, it) }.map { stem + it } }
            .toSet() - key

        /** Whether [word] is the plural of an abbreviation: `LLMs`, `GPUs`. */
        private fun isAbbreviations(word: String): Boolean =
            word.length >= MIN_LENGTH && word.last() == 's' && word.dropLast(1).all { it.isUpperCase() }

        fun isMixedCase(word: String): Boolean =
            word.length >= 5 && word.all { it.isLetter() } && word.drop(1).any { it.isUpperCase() } &&
                word.count { it.isLowerCase() } >= 2

        /** The letters [plain] holds, one bit each, and one for all others. */
        private fun lettersOf(plain: String): Int =
            plain.fold(0) { bits, c -> bits or (1 shl if (c in 'a'..'z') c - 'a' else 26) }
    }
}
